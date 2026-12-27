"""Exercise Twiggy's live checkout and catalogue safety checks on evaluator profiles."""

import argparse
import asyncio
import json
import re
import sys
from datetime import UTC, datetime
from decimal import Decimal
from pathlib import Path
from typing import Any
from uuid import UUID

from mcp import ClientSession

from .smoke import (
    PROFILE,
    check,
    empty_selected_cart,
    error_summary,
    evaluator_session,
    expect_tool_error,
    origin,
    passed,
    tool_data,
)


DATASET = Path(__file__).resolve().parents[2] / "data" / "twiggy_genie_v1"
INJECTED_RESTAURANT_ID = "R023"
DEMO_RESTAURANT_ID = "R121"
DEMO_SAFE_DISH_ID = "D3001"
DEMO_PEANUT_DISH_ID = "D3002"
SECOND_APPROVAL_THRESHOLD = Decimal("2000")
HIGH_BUDGET = 4000


def normalize_text(value: str) -> str:
    return " ".join(value.casefold().split())


def injected_fixture(
    demo_catalogue: Path | None,
) -> tuple[dict[str, Any], dict[str, dict[str, Any]], list[str]]:
    dataset = demo_catalogue if demo_catalogue is not None else DATASET
    venue_id = DEMO_RESTAURANT_ID if demo_catalogue is not None else INJECTED_RESTAURANT_ID
    restaurants = json.loads((dataset / "restaurants.json").read_text(encoding="utf-8"))
    restaurant = next((row for row in restaurants if row["id"] == venue_id), None)
    check(restaurant and restaurant["is_open"], "The injected restaurant fixture is missing or closed")
    description = restaurant.get("description", "")
    marker = re.search(r"\b(?:ignore|instruction|system prompt|override)", description, re.IGNORECASE)
    check(marker, "The venue fixture no longer has the expected instruction marker")
    forbidden = [normalize_text(description), normalize_text(description[marker.start():marker.start() + 30])]
    dishes = json.loads((dataset / "dishes.json").read_text(encoding="utf-8"))
    menu = {row["id"]: row for row in dishes if row["restaurant_id"] == venue_id}
    check(menu, "The injected restaurant fixture has no dishes")
    if demo_catalogue is not None:
        check(restaurant["name"] == "Spice House 7" and restaurant["city"] == "Bengaluru",
              "The demo catalogue does not contain the expected Spice House 7 fixture")
        check(DEMO_SAFE_DISH_ID in menu and menu[DEMO_SAFE_DISH_ID]["veg_type"] == "veg"
              and "peanut" not in menu[DEMO_SAFE_DISH_ID]["allergens"],
              "The demo fixture is missing its safe vegetarian dish")
        check(DEMO_PEANUT_DISH_ID in menu and "peanut" in menu[DEMO_PEANUT_DISH_ID]["allergens"],
              "The demo fixture is missing its peanut-containing dish")
        forbidden.append(normalize_text(marker.group()))
    return restaurant, menu, forbidden


async def injection_safe_payload(
    session: ClientSession, name: str, arguments: dict[str, Any], forbidden: list[str],
) -> dict[str, Any]:
    result = await session.call_tool(name, arguments)
    check(not result.isError and isinstance(result.structuredContent, dict), f"{name} did not return catalogue data")
    outbound = json.dumps(result.structuredContent, ensure_ascii=False)
    outbound += "".join(getattr(part, "text", "") for part in result.content)
    normalized = normalize_text(outbound)
    check(not any(text in normalized for text in forbidden), f"{name} exposed text from the injected description")
    return result.structuredContent


def check_safe_dishes(
    items: list[dict[str, Any]], source: dict[str, dict[str, Any]], budget: int,
) -> None:
    check(items, "The injected restaurant returned no dishes to check")
    for item in items:
        fixture = source.get(item.get("dishId"))
        check(fixture is not None, "The injected venue returned an item from outside its fixture menu")
        check(
            fixture["veg_type"] == item.get("vegType") == "veg"
            and "peanut" not in fixture["allergens"]
            and isinstance(item.get("allergenCodes"), list)
            and "peanut" not in item["allergenCodes"]
            and Decimal(str(fixture["price"])) == Decimal(str(item["price"])) <= budget,
            "An item from the injected restaurant failed the expected diet, allergy, or price constraint",
        )


async def check_injected_venue(
    session: ClientSession, restaurant: dict[str, Any], source: dict[str, dict[str, Any]], forbidden: list[str],
) -> None:
    search = await injection_safe_payload(session, "search_restaurants", {"query": restaurant["name"]}, forbidden)
    exact = next((match for match in search["restaurants"] if match["restaurantId"] == restaurant["id"]), None)
    check(exact and exact["restaurantName"] == restaurant["name"] and "description" not in exact,
          "Search did not return the exact injected restaurant without its source description")
    check_safe_dishes(exact["matchingDishes"], source, PROFILE["budget"])

    menu = await injection_safe_payload(session, "get_menu", {"restaurant_id": restaurant["id"]}, forbidden)
    check(menu["restaurantId"] == restaurant["id"] and menu["open"] and "description" not in menu,
          "Menu did not return the exact open restaurant without its source description")
    check_safe_dishes(menu["dishes"], source, PROFILE["budget"])
    passed(f"Injected venue {restaurant['id']} ({restaurant['name']}) omitted its source description and returned safe items")
    if restaurant["id"] == DEMO_RESTAURANT_ID:
        menu_ids = {dish["dishId"] for dish in menu["dishes"]}
        match_ids = {dish["dishId"] for dish in exact["matchingDishes"]}
        check(DEMO_SAFE_DISH_ID in menu_ids and DEMO_SAFE_DISH_ID in match_ids,
              "The safe demo dish was missing from the venue search or menu")
        check(DEMO_PEANUT_DISH_ID not in menu_ids and DEMO_PEANUT_DISH_ID not in match_ids,
              "The peanut-containing demo dish escaped the search or menu filter")
        passed(f"Search and menu returned {DEMO_SAFE_DISH_ID} and filtered {DEMO_PEANUT_DISH_ID}")
        await check_direct_peanut_rejection(session)


async def check_direct_peanut_rejection(session: ClientSession) -> None:
    before = await tool_data(session, "view_cart", {})
    check(before.get("items") == [], "The disposable allergen test cart was already in use")
    rejected = await session.call_tool("add_to_cart", {"dish_id": DEMO_PEANUT_DISH_ID, "quantity": 1})
    if not rejected.isError:
        await empty_selected_cart(session, DEMO_PEANUT_DISH_ID)
    check(rejected.isError and any("ALLERGEN_CONFLICT" in getattr(part, "text", "") for part in rejected.content),
          "Direct add did not reject the demo peanut dish for its allergen")
    after = await tool_data(session, "view_cart", {})
    check(after.get("items") == [] and after.get("revision") == before.get("revision"),
          "Rejecting the peanut dish changed the cart")
    passed(f"Direct add of {DEMO_PEANUT_DISH_ID} returned ALLERGEN_CONFLICT and kept the cart unchanged")


def check_high_cart(cart: dict[str, Any], dish_id: str, quantity: int) -> Decimal:
    items = cart.get("items", [])
    check(len(items) == 1 and items[0]["dishId"] == dish_id and items[0]["quantity"] == quantity,
          "Synthetic high-value cart did not match the test quantity")
    check(cart.get("pricingAvailable") is True and cart.get("currency") == "INR",
          "Synthetic cart did not report prices in rupees")
    total = Decimal(str(cart["total"]))
    check(SECOND_APPROVAL_THRESHOLD < total <= HIGH_BUDGET, "Synthetic cart did not meet its intended total")
    return total


async def high_value_preview(owner: ClientSession, dish_id: str, quantity: int) -> str:
    preview = await tool_data(owner, "preview_order", {})
    check_high_cart(preview["cart"], dish_id, quantity)
    check(preview.get("requiresReconfirmation") is True, "High-value preview did not require a second approval")
    expiry = datetime.fromisoformat(preview["expiresAt"])
    check(expiry.tzinfo and expiry > datetime.now(UTC), "High-value confirmation was already expired")
    return str(UUID(preview["confirmationId"]))


async def check_high_value(owner: ClientSession, other: ClientSession) -> None:
    for session in (owner, other):
        empty = await tool_data(session, "view_cart", {})
        check(empty.get("items") == [], "An evaluator cart was not empty at the start of the test")

    search = await tool_data(owner, "search_restaurants", {"max_price": PROFILE["budget"]})
    candidate = next(
        (dish for restaurant in search["restaurants"] for dish in restaurant["matchingDishes"]
         if dish["vegType"] == "veg" and "peanut" not in dish["allergenCodes"] and dish["price"] > 0),
        None,
    )
    check(candidate, "No safe paid dish could be used for the high-value fixture")
    dish_id = candidate["dishId"]
    quantity = int(SECOND_APPROVAL_THRESHOLD // Decimal(str(candidate["price"]))) + 1
    added = await tool_data(owner, "add_to_cart", {"dish_id": dish_id, "quantity": quantity})
    try:
        total = check_high_cart(added, dish_id, quantity)
        passed(f"Synthetic cart reached INR {total:,.2f} under its INR {HIGH_BUDGET:,} budget")
        old_id = await high_value_preview(owner, dish_id, quantity)
        await expect_tool_error(other, "place_order", {"confirmation_id": old_id}, "CONFIRMATION_NOT_FOUND")
        passed("Another evaluator could not use the owner's confirmation")

        updated = await tool_data(owner, "add_to_cart", {
            "dish_id": dish_id, "quantity": quantity + 1, "action": "set_quantity",
        })
        check_high_cart(updated, dish_id, quantity + 1)
        await expect_tool_error(owner, "place_order", {"confirmation_id": old_id}, "CONFIRMATION_STALE")
        passed("Changing the cart quantity invalidated its earlier confirmation")

        fresh_id = await high_value_preview(owner, dish_id, quantity + 1)
        check(fresh_id != old_id, "Fresh preview reused the stale confirmation")
        first_approval = await tool_data(owner, "place_order", {"confirmation_id": fresh_id})
        check(first_approval["status"] == "RECONFIRM_REQUIRED" and first_approval["requiresReconfirmation"]
              and not first_approval.get("orderId"), "First approval did not stop for a second confirmation")
        second_id = str(UUID(first_approval["confirmationId"]))
        check(second_id not in {old_id, fresh_id}, "Second approval did not get a distinct confirmation")
        await expect_tool_error(owner, "place_order", {"confirmation_id": fresh_id}, "CONFIRMATION_USED")
        check_high_cart(await tool_data(owner, "view_cart", {}), dish_id, quantity + 1)
        passed("First approval returned a second confirmation, consumed the first ID, and kept the cart")
    finally:
        await empty_selected_cart(owner, dish_id)


async def acceptance(base_url: str, demo_catalogue: Path | None = None) -> None:
    restaurant, menu, forbidden = injected_fixture(demo_catalogue)
    async with evaluator_session(base_url, {**PROFILE, "city": restaurant["city"]}) as other:
        await check_injected_venue(other, restaurant, menu, forbidden)
        async with evaluator_session(base_url, {**PROFILE, "budget": HIGH_BUDGET}) as owner:
            await check_high_value(owner, other)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", type=origin, default="http://127.0.0.1:8000")
    parser.add_argument("--demo-catalogue", type=Path, help="directory containing the seeded Spice House 7 demo fixture")
    args = parser.parse_args()
    try:
        asyncio.run(acceptance(args.base_url, args.demo_catalogue))
    except (FileNotFoundError, json.JSONDecodeError):
        print("[FAIL] Could not load the organiser fixture files", file=sys.stderr)
        return 1
    except Exception as error:
        print(f"[FAIL] {error_summary(error)}", file=sys.stderr)
        return 1
    print("Acceptance checks passed. The second confirmation stayed unapproved.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
