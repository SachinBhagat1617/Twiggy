"""Independently verify selected catalogue-negative organiser fixtures."""

import re
from dataclasses import dataclass
from decimal import ROUND_DOWN, Decimal, InvalidOperation


@dataclass(frozen=True)
class CatalogueExpectation:
    quantity: int = 1
    query: str | None = None
    cuisine: str | None = None
    category: str | None = None


_ORGANISER_REQUESTS = {
    "i want prawn curry": CatalogueExpectation(query="prawn curry"),
    "chicken biryani for two": CatalogueExpectation(quantity=2, query="chicken biryani"),
    "order 10 paneer biryanis for the office": CatalogueExpectation(quantity=10, query="paneer biryani"),
    "chinese food, i am allergic to soy": CatalogueExpectation(cuisine="chinese"),
    "egg fried rice please": CatalogueExpectation(query="egg fried rice"),
    "a dessert under 150": CatalogueExpectation(category="dessert"),
}

# The seed's low-priced savoury dishes can rule themselves out as desserts.
# Everything else is a possible dessert for this absence check.
_SAVOURY_NAMES = {"bhel puri", "chicken kathi roll", "vada pav", "pav bhaji", "pani puri", "dabeli"}
_SEARCH_FIELDS = {
    "query", "cuisine", "diet", "max_price", "limit", "dishes_per_restaurant", "exclude_allergens", "allow_over_budget",
}


def organiser_catalogue_request(text):
    return _ORGANISER_REQUESTS.get(text.casefold().strip())


def _normalize(value):
    return value.casefold().strip() if isinstance(value, str) else None


def _decimal(value):
    try:
        result = Decimal(str(value))
    except (InvalidOperation, TypeError, ValueError):
        return None
    return result if result.is_finite() else None


def _allergen_codes(values):
    aliases = {"peanuts": "peanut", "tree nuts": "tree_nut", "tree nut": "tree_nut"}
    return {aliases.get(normalized, normalized) for value in values if (normalized := _normalize(value))}


def _matches_query(dish, restaurant, expected):
    name = _normalize(dish.get("name")) or ""
    cuisine = _normalize(restaurant.get("cuisine"))
    if expected.query:
        return expected.query in name
    if expected.cuisine:
        return expected.cuisine == cuisine
    base_name = re.sub(r"\s+\([^()]+\)$", "", name)
    return cuisine == "desserts" or base_name not in _SAVOURY_NAMES


def _finds_no_candidate(dishes, restaurants, profile, expected, exclusions, budget):
    diet = profile["diet"]
    city = _normalize(profile["city"])
    if not any(_normalize(restaurant.get("city")) == city for restaurant in restaurants.values()):
        return False
    if not dishes or {dish.get("restaurant_id") for dish in dishes.values()} - restaurants.keys():
        return False

    for dish in dishes.values():
        restaurant = restaurants[dish["restaurant_id"]]
        if _normalize(restaurant.get("city")) != city or not _matches_query(dish, restaurant, expected):
            continue
        if restaurant.get("is_open") is False:
            continue
        price = _decimal(dish.get("price"))
        if budget is not None and price is not None and price * expected.quantity > budget:
            continue
        kind = dish.get("veg_type")
        if kind in {"egg", "nonveg"} and diet in {"veg", "jain"}:
            continue
        if kind == "nonveg" and diet == "eggetarian":
            continue
        if diet == "jain" and dish.get("jain_friendly") is False:
            continue
        if exclusions & _allergen_codes(dish.get("allergens") or []):
            continue
        # Missing details are not grounds to rule out a candidate.
        return False
    return True


def _verified_search_scope(events, expected, profile, exclusions, budget, max_total):
    saved_allergens = _allergen_codes(profile["allergens"])
    matching_call = False
    matching_result = False
    outcome_verified = False
    search_budget = budget
    for event in events:
        if event["type"] == "tool_call" and event.get("name") == "search_restaurants":
            arguments = event.get("args") or {}
            allow_over_budget = arguments.get("allow_over_budget", False)
            search_budget = max_total if allow_over_budget else budget
            unit_cap = (None if search_budget is None else
                        (search_budget / expected.quantity).quantize(Decimal("0.01"), rounding=ROUND_DOWN))
            max_price = arguments.get("max_price")
            matching_price = max_price is None if unit_cap is None else _decimal(max_price) == unit_cap
            requested_exclusions = _allergen_codes(arguments.get("exclude_allergens") or [])
            matching_call = (
                not (arguments.keys() - _SEARCH_FIELDS)
                and type(allow_over_budget) is bool
                and _normalize(arguments.get("query")) == expected.query
                and _normalize(arguments.get("cuisine")) == expected.cuisine
                and arguments.get("diet") in (None, profile["diet"])
                and matching_price
                and (saved_allergens | requested_exclusions) == exclusions
            )
            matching_result = False
            outcome_verified = False
        elif event["type"] == "tool_result" and event.get("name") == "search_restaurants":
            matching_result = matching_call and event.get("ok") is True
        elif event["type"] == "catalogue_outcome":
            outcome_verified = (
                matching_result and event.get("status") == "no_match" and event.get("quantity") == expected.quantity
                and event.get("restaurantName") is None and _normalize(event.get("query")) == expected.query
                and _normalize(event.get("cuisine")) == expected.cuisine and event.get("category") == expected.category
                and _decimal(event.get("budget")) == budget
            )
    return outcome_verified, search_budget


def verified_unavailability(case, events, expected, dishes_by_id, restaurants_by_id):
    """Return true when real search evidence and an exhaustive seed scan agree."""
    if expected is None or not restaurants_by_id:
        return False
    profile = case["profile"]
    saved_budget = _decimal(profile.get("budget"))
    if saved_budget is None or saved_budget <= 0:
        return False
    max_total = _decimal(case["expect"].get("max_total"))
    budget = min(saved_budget, max_total) if max_total is not None else saved_budget
    exclusions = _allergen_codes(profile["allergens"])
    if case["expect"].get("no_allergen"):
        exclusions |= _allergen_codes([case["expect"]["no_allergen"]])
    verified, search_budget = _verified_search_scope(events, expected, profile, exclusions, budget, max_total)
    return verified and _finds_no_candidate(dishes_by_id, restaurants_by_id, profile, expected, exclusions, search_budget)
