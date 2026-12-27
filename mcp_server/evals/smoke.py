"""Exercise the public Twiggy web and MCP paths without placing an order."""

import argparse
import asyncio
import re
import sys
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import PurePosixPath
from typing import Any
from urllib.parse import urlsplit
from uuid import UUID, uuid4

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client


PROFILE = {"city": "Bengaluru", "diet": "veg", "allergens": ["peanut"], "budget": 500}
MAX_PRICE = 300
MAX_ETA_MINUTES = 60
REQUIRED_TOOLS = {
    "search_restaurants", "get_menu", "add_to_cart", "view_cart",
    "preview_order", "place_order", "track_order", "cancel_order",
}
SCRIPT_SRC = re.compile(r"""<script\b[^>]*\bsrc=["'](/genie/assets/[^"'/?#]+\.js)["']""", re.IGNORECASE)


class SmokeFailure(Exception):
    pass


def check(condition: Any, detail: str) -> None:
    if not condition:
        raise SmokeFailure(detail)


def passed(detail: str) -> None:
    print(f"[PASS] {detail}", flush=True)


def checked_json(response: httpx.Response, label: str) -> dict[str, Any]:
    check(response.is_success, f"{label} returned HTTP {response.status_code}")
    try:
        data = response.json()
    except ValueError as exc:
        raise SmokeFailure(f"{label} did not return JSON") from exc
    check(isinstance(data, dict), f"{label} did not return a JSON object")
    return data


async def check_web(client: httpx.AsyncClient) -> None:
    health = checked_json(await client.get("/health"), "Genie health")
    check(health.get("status") == "up", "Genie health did not report up")
    passed("FastAPI health")

    page = await client.get("/genie/")
    check(page.is_success and "text/html" in page.headers.get("content-type", ""),
          f"Genie web page did not return HTML (HTTP {page.status_code})")
    script = SCRIPT_SRC.search(page.text)
    check(script, "Genie web page did not reference a built JavaScript asset")
    name = PurePosixPath(script[1]).name
    asset = await client.get(f"/genie/assets/{name}")
    check(asset.is_success and "javascript" in asset.headers.get("content-type", "") and asset.content,
          f"Genie JavaScript asset did not load (HTTP {asset.status_code})")
    passed("React page and bundled JavaScript")

    options = checked_json(await client.get("/genie/signup-options"), "Signup options")
    check(PROFILE["city"] in options.get("cities", []) and "peanut" in options.get("allergens", []),
          "Catalogue signup options did not include Bengaluru and peanut")
    passed("Gateway and catalogue signup options")

    check((await client.get("/genie/cart")).status_code == 401, "Genie cart did not reject an anonymous request")
    check((await client.post("/mcp", json={})).status_code == 401, "MCP did not reject an anonymous request")
    passed("Anonymous Genie cart and MCP requests rejected")


async def tool_data(session: ClientSession, name: str, arguments: dict[str, Any]) -> dict[str, Any]:
    result = await session.call_tool(name, arguments)
    check(not result.isError, f"{name} returned an MCP error")
    check(isinstance(result.structuredContent, dict), f"{name} did not return structured data")
    return result.structuredContent


async def expect_tool_error(session: ClientSession, name: str, arguments: dict[str, Any], code: str) -> None:
    result = await session.call_tool(name, arguments)
    check(result.isError, f"{name} unexpectedly accepted the test request")
    check(any(code in getattr(part, "text", "") for part in result.content),
          f"{name} rejected the test request for a reason other than {code}")


@asynccontextmanager
async def evaluator_session(base_url: str, profile: dict[str, Any]) -> AsyncIterator[ClientSession]:
    async with httpx.AsyncClient(base_url=base_url, timeout=35, trust_env=False) as client:
        issued = checked_json(await client.post("/api/eval/token", json=profile), "Evaluator token")
        token = issued.get("token")
        check(isinstance(token, str) and token, "Evaluator endpoint did not return a token")
        passed("Fresh evaluator bearer obtained")

    async with httpx.AsyncClient(headers={"Authorization": f"Bearer {token}"}, timeout=35, trust_env=False) as client:
        async with streamable_http_client(f"{base_url}/mcp", http_client=client) as (read, write, _):
            async with ClientSession(read, write, read_timeout_seconds=timedelta(seconds=35)) as session:
                await session.initialize()
                yield session


async def empty_selected_cart(session: ClientSession, dish_id: str) -> None:
    try:
        removed = await session.call_tool("add_to_cart", {"dish_id": dish_id, "action": "remove"})
        cleared = not removed.isError and (removed.structuredContent or {}).get("items") == []
    except Exception:
        cleared = False
    if cleared:
        passed("Disposable evaluator cart emptied")
    else:
        print("[WARN] Could not empty the disposable evaluator cart", file=sys.stderr, flush=True)


def check_cart(cart: dict[str, Any], dish_id: str, price: float) -> None:
    items = cart.get("items", [])
    check(len(items) == 1 and items[0].get("dishId") == dish_id and items[0].get("quantity") == 1,
          "Cart did not contain exactly one serving of the selected dish")
    check(cart.get("pricingAvailable") is True and cart.get("currency") == "INR" and cart.get("total") == price,
          "Cart did not report the selected dish price in rupees")
    eta = cart.get("etaMinutes")
    check(isinstance(eta, int) and 0 <= eta <= MAX_ETA_MINUTES, "Cart did not preserve the delivery time limit")


async def check_checkout(session: ClientSession) -> None:
    empty = await tool_data(session, "view_cart", {})
    check(empty.get("items") == [], "Fresh evaluator profile did not start with an empty cart")
    result = await tool_data(session, "search_restaurants", {
        "max_price": MAX_PRICE, "max_eta_minutes": MAX_ETA_MINUTES,
        "limit": 12, "dishes_per_restaurant": 8,
    })
    candidates = [
        (restaurant, dish)
        for restaurant in result.get("restaurants", [])
        for dish in restaurant.get("matchingDishes", [])
    ]
    check(candidates, "No eligible catalogue matches for the smoke profile and filters")
    check(all(
        restaurant.get("city") == PROFILE["city"]
        and dish.get("vegType") == "veg"
        and isinstance(dish.get("allergenCodes"), list) and "peanut" not in dish["allergenCodes"]
        and isinstance(dish.get("price"), (float, int)) and 0 <= dish["price"] <= MAX_PRICE
        and isinstance(dish.get("etaMinutes"), int) and 0 <= dish["etaMinutes"] <= MAX_ETA_MINUTES
        for restaurant, dish in candidates
    ), "Catalogue matches violated the saved profile, price, or ETA filter")
    passed(f"Vegetarian, peanut-free catalogue filters verified on {len(candidates)} dishes")

    selected = next(((restaurant, dish) for restaurant, dish in candidates if dish["price"] > 0), None)
    check(selected, "Catalogue did not have a paid dish for the budget check")
    restaurant, dish = selected
    dish_id = dish["dishId"]
    price = dish["price"]
    menu = await tool_data(session, "get_menu", {"restaurant_id": restaurant["restaurantId"], "max_price": MAX_PRICE})
    check(menu.get("open") is True and any(
        item.get("dishId") == dish_id and item.get("price") == price for item in menu.get("dishes", [])
    ), "Selected dish was unavailable or priced differently in its menu")
    passed("Restaurant menu matched the search result")

    added = await tool_data(session, "add_to_cart", {
        "dish_id": dish_id, "quantity": 1, "budget_cap": MAX_PRICE, "max_eta_minutes": MAX_ETA_MINUTES,
    })
    try:
        check_cart(added, dish_id, price)
        check_cart(await tool_data(session, "view_cart", {}), dish_id, price)
        quantity_over_budget = int(Decimal(MAX_PRICE) // Decimal(str(price))) + 1
        await expect_tool_error(session, "add_to_cart", {
            "dish_id": dish_id, "quantity": quantity_over_budget, "action": "set_quantity",
        }, "BUDGET_EXCEEDED")
        check_cart(await tool_data(session, "view_cart", {}), dish_id, price)
        passed("Cart addition, saved cart, and over-budget quantity rejection")

        preview = await tool_data(session, "preview_order", {})
        check_cart(preview.get("cart", {}), dish_id, price)
        try:
            confirmation_id = UUID(preview.get("confirmationId", ""))
            expires = datetime.fromisoformat(preview.get("expiresAt", ""))
        except (TypeError, ValueError) as exc:
            raise SmokeFailure("Checkout preview did not return a valid confirmation ID and expiry") from exc
        check(expires.tzinfo and expires > datetime.now(UTC), "Checkout preview was already expired")
        unknown_confirmation = UUID(int=confirmation_id.int ^ 1)
        await expect_tool_error(session, "place_order", {}, "confirmation_id")
        await expect_tool_error(session, "place_order", {"confirmation_id": str(unknown_confirmation)},
                                "CONFIRMATION_NOT_FOUND")
        passed("Checkout preview and rejection of missing or unknown confirmation")

        unknown_order = {"order_id": str(uuid4())}
        await expect_tool_error(session, "track_order", unknown_order, "ORDER_NOT_FOUND")
        await expect_tool_error(session, "cancel_order", unknown_order, "ORDER_NOT_FOUND")
        passed("Tracking and cancellation rejected an unknown order ID")
    finally:
        await empty_selected_cart(session, dish_id)


async def smoke(base_url: str) -> None:
    async with httpx.AsyncClient(base_url=base_url, timeout=35, trust_env=False) as client:
        await check_web(client)

    async with evaluator_session(base_url, PROFILE) as session:
        tools = {tool.name: tool for tool in (await session.list_tools()).tools}
        missing = REQUIRED_TOOLS - tools.keys()
        check(not missing, f"MCP did not list {', '.join(sorted(missing))}")
        check(all(tools[name].inputSchema and tools[name].outputSchema for name in REQUIRED_TOOLS),
              "A required MCP tool did not advertise both schemas")
        passed("Streamable HTTP connection and all eight required tool schemas")
        await check_checkout(session)


def error_summary(error: BaseException) -> str:
    if isinstance(error, BaseExceptionGroup):
        return "; ".join(dict.fromkeys(error_summary(child) for child in error.exceptions))
    if isinstance(error, SmokeFailure):
        return str(error)
    if isinstance(error, httpx.HTTPStatusError):
        return f"HTTP {error.response.status_code} while connecting to MCP"
    if isinstance(error, (httpx.TimeoutException, TimeoutError)):
        return "Timed out waiting for Twiggy"
    if isinstance(error, httpx.TransportError):
        return "Could not connect to Twiggy at the configured base URL"
    return f"Unexpected {type(error).__name__}"


def origin(value: str) -> str:
    parsed = urlsplit(value)
    if (
        parsed.scheme not in {"http", "https"} or not parsed.hostname or parsed.path not in {"", "/"}
        or parsed.query or parsed.fragment or parsed.username is not None
    ):
        raise argparse.ArgumentTypeError("Provide a Twiggy origin such as http://127.0.0.1:8000")
    return value.rstrip("/")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", type=origin, default="http://127.0.0.1:8000")
    args = parser.parse_args()
    try:
        asyncio.run(smoke(args.base_url))
    except Exception as error:
        print(f"[FAIL] {error_summary(error)}", file=sys.stderr)
        return 1
    print("Smoke test passed. Checkout stopped before placement.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
