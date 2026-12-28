from decimal import Decimal
from typing import TYPE_CHECKING, Any

from pydantic import TypeAdapter

from .models import Diet, Dish, Profile, Restaurant

if TYPE_CHECKING:
    from .commerce import Commerce


_ALLERGEN_ALIASES = {
    "peanuts": "peanut",
    "moongfali": "peanut",
    "mungfali": "peanut",
    "मूंगफली": "peanut",
    "मूँगफली": "peanut",
    "tree nut": "tree_nut",
    "tree nuts": "tree_nut",
    "tree-nut": "tree_nut",
    "tree-nuts": "tree_nut",
    "tree_nuts": "tree_nut",
}
_RESTAURANTS = TypeAdapter(list[Restaurant])


def allergen_codes(codes: list[str] | None) -> set[str]:
    normalized = {code.strip().casefold() for code in codes or []}
    if "" in normalized:
        raise ValueError("Use nonblank catalogue allergen codes.")
    return {_ALLERGEN_ALIASES.get(code, code) for code in normalized}


def eligible_dish(dish: Dish, diet: Diet, exclusions: set[str], budget: Decimal | None) -> bool:
    if exclusions.intersection(allergen_codes(dish.allergen_codes)) or (
        budget is not None and Decimal(str(dish.price)) > budget
    ):
        return False
    if diet == "jain":
        return dish.veg_type == "veg" and dish.jain_friendly
    if diet == "veg":
        return dish.veg_type == "veg"
    if diet == "eggetarian":
        return dish.veg_type in {"veg", "egg"}
    return True


def within_delivery_limit(dish: Dish, limit: int | None) -> bool:
    return limit is None or (dish.eta_minutes is not None and dish.eta_minutes <= limit)


async def search_catalogue(
    commerce: "Commerce", token: str, user: Profile, diet: Diet, budget: Decimal | None, exclusions: set[str],
    **filters: Any,
) -> list[Restaurant]:
    params = {
        **{key: value for key, value in filters.items() if value is not None},
        "city": user.city,
        "diet": diet,
    }
    if budget is not None:
        params["maxPrice"] = str(budget)
    if user.lat is not None and user.lng is not None:
        params.update(lat=user.lat, lng=user.lng)
    if exclusions:
        params["excludeAllergens"] = sorted(exclusions)
    payload = await commerce.request(token, "GET", "/api/restaurants", params=params)
    return _RESTAURANTS.validate_python(payload)
