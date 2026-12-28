import asyncio
import re
from collections.abc import Awaitable, Callable
from datetime import datetime, timedelta, timezone
from typing import Literal

from .catalogue import allergen_codes, eligible_dish, search_catalogue, within_delivery_limit
from .commerce import Commerce, CommerceError
from .memory import PreferenceMemory
from .models import Dish, DishType, Profile, WireModel
from .weather import LocalWeather, WeatherConditions


_INDIA_TIME = timezone(timedelta(hours=5, minutes=30))
_WET_CODES = {51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99}
_WARM_FOOD = re.compile(r"\b(soup|sambar|rasam|khichdi|dal|bhaji|pakora|vada|chai)\b")
_REFRESHING_FOOD = re.compile(r"\b(salad|lassi|buttermilk|raita|juice|fruit custard|curd rice|lemon rice)\b")
_LIGHT_FOOD = re.compile(r"\b(idli|upma|poha|jeera rice)\b")
BREAKFAST_FOODS = re.compile(r"\b(idli|dosa|upma|poha|vada|paratha|uthappam|uttapam)\b")
DEFAULT_RECOMMENDATION_COUNT = 3
MealPeriod = Literal["breakfast", "lunch", "snacks"]
_LUNCH = re.compile(
    r"\b(?:biryani|thali|rice|pulao|khichdi|dal|curry|makhani|kadai|rogan josh|chole bhature|bowl|"
    r"noodles?|manchurian|kung pao|butter chicken|chettinad chicken|crab masala|paneer butter masala)\b"
)
SNACK_FOODS = re.compile(
    r"\b(?:vada|pakoras?|samosas?|chaat|sandwich(?:es)?|momos?|dabeli|pav bhaji|(?:bhel|pani) puri|"
    r"rolls?|kebabs?|chilli paneer|fish fry|cutlets?|chai|chikki)\b"
)
_MEAL_CHOICES = {
    "breakfast": (BREAKFAST_FOODS, "Breakfast pick"),
    "lunch": (_LUNCH, "Lunch pick"),
    "snacks": (SNACK_FOODS, "Snack pick"),
}
_DISH_VARIANTS = re.compile(r"(?: (?:regular|large|special|combo))+$")
_HINT_SUFFIX = re.compile(r" (?:food|foods|dish|dishes|cuisine|restaurant)$")
_SPICE_HINT = re.compile(r"(very spicy|extra spicy|less spicy|non spicy|low spice|spicy|mild)(?: (.+))?")


class Suggestion(WireModel):
    dish_id: str
    dish_name: str
    restaurant_id: str
    restaurant_name: str
    price: float
    eta_minutes: int | None
    rating: float | None
    spice_level: int
    veg_type: DishType
    jain_friendly: bool
    reason: str


class WelcomeRecommendations(WireModel):
    city: str
    meal_period: MealPeriod
    weather: WeatherConditions | None
    suggestions: list[Suggestion]
    nonveg_fallback: bool = False
    eta_limit_minutes: int | None = None


def _words(value: str) -> str:
    return " ".join(re.findall(r"[^\W_]+", value.casefold()))


def _meal_period(hour: int) -> MealPeriod:
    if 5 <= hour < 11:
        return "breakfast"
    if 11 <= hour < 18:
        return "lunch"
    return "snacks"


def _matches_hint(phrase: str, dish: Dish, dish_name: str, restaurant_name: str, cuisine: str) -> bool:
    spice_hint = _SPICE_HINT.fullmatch(phrase)
    if spice_hint:
        spice, food = spice_hint.groups()
        minimum = {"very spicy": 4, "extra spicy": 4, "spicy": 3}.get(spice)
        matches_spice = dish.spice_level >= minimum if minimum is not None else dish.spice_level <= 2
        if not matches_spice or food is None:
            return matches_spice
        phrase = food
    return any(f" {phrase} " in f" {name} " for name in (dish_name, restaurant_name, cuisine))


def _weather_fit(name: str, weather: WeatherConditions | None) -> tuple[int, str]:
    if weather is None:
        return 0, ""
    if weather.weather_code in _WET_CODES and _WARM_FOOD.search(name):
        return 2, "A warm pick for rainy weather"
    if weather.temperature_c < 22 and _WARM_FOOD.search(name):
        return 2, "A warm pick for cooler weather"
    if weather.temperature_c >= 30 and weather.weather_code not in _WET_CODES:
        if _REFRESHING_FOOD.search(name):
            return 2, "A refreshing pick for hot weather"
        if _LIGHT_FOOD.search(name):
            return 1, "A light pick for hot weather"
    return 0, ""


async def recommend_dishes(
    commerce: Commerce, memory: PreferenceMemory, token: str,
    weather_lookup: Callable[[Profile], Awaitable[LocalWeather | None]],
    *, nonveg_only: bool = False, limit: int = DEFAULT_RECOMMENDATION_COUNT, prefer_meal_period: bool = False,
    max_eta_minutes: int | None = None,
) -> WelcomeRecommendations:
    user = Profile.model_validate(await commerce.profile(token))
    max_eta_minutes = user.delivery_limit(max_eta_minutes)
    if max_eta_minutes is not None and (user.lat is None or user.lng is None):
        raise CommerceError(400, "DELIVERY_LOCATION_REQUIRED",
                            "Save a delivery pin to find dishes within your delivery time limit.")
    exclusions = allergen_codes(user.allergens)
    restaurants, local_weather, memory_context = await asyncio.gather(
        search_catalogue(commerce, token, user, user.diet, user.budget, exclusions,
                         vegType="nonveg" if nonveg_only else None, maxEtaMinutes=max_eta_minutes),
        weather_lookup(user),
        memory.context(token),
    )
    weather = local_weather.weather if local_weather else None
    saved_hints = [(_HINT_SUFFIX.sub("", _words(hint["value"])), hint["kind"])
                   for hint in memory_context["savedPreferences"]]
    usual_dish_ids = {item["dishId"] for order in memory_context["recentDeliveredOrders"] for item in order["items"]}
    meal_period = _meal_period(datetime.now(_INDIA_TIME).hour)
    meal_pattern, meal_reason = _MEAL_CHOICES[meal_period]

    ranked: list[tuple[tuple[bool, int, int, bool, int, bool, float, float, float], str, Suggestion]] = []
    for restaurant in restaurants:
        restaurant_name, cuisine = _words(restaurant.restaurant_name), _words(restaurant.cuisine)
        for dish in restaurant.matching_dishes:
            if nonveg_only and dish.veg_type != "nonveg":
                continue
            if not eligible_dish(dish, user.diet, exclusions, user.budget):
                continue
            if not within_delivery_limit(dish, max_eta_minutes):
                continue
            dish_name = _words(dish.name)
            matched = {kind for phrase, kind in saved_hints
                       if phrase and _matches_hint(phrase, dish, dish_name, restaurant_name, cuisine)}
            if "dislike" in matched:
                continue
            preference = 2 if "usual" in matched else int("like" in matched)
            ordered = dish.dish_id in usual_dish_ids
            weather_rank, weather_reason = _weather_fit(dish_name, weather)
            meal_fit = bool(meal_pattern.search(dish_name))
            spice_distance = (abs(dish.spice_level - user.preferred_spice_level)
                              if user.preferred_spice_level is not None else 0)
            reasons = []
            if preference:
                reasons.append("Matches a saved preference")
            if ordered:
                reasons.append("From your past orders")
            if weather_reason:
                reasons.append(weather_reason)
            if meal_fit:
                reasons.append(meal_reason)
            if user.preferred_spice_level is not None and spice_distance == 0:
                reasons.append("Matches your spice preference")
            reason = " · ".join(reasons) or "Fits your profile and budget"
            eta = dish.eta_minutes if dish.eta_minutes is not None else float("inf")
            score = (prefer_meal_period and meal_fit, -spice_distance, preference, ordered, weather_rank, meal_fit,
                     restaurant.rating, -eta, -dish.price)
            ranked.append((score, _DISH_VARIANTS.sub("", dish_name), Suggestion(
                dish_id=dish.dish_id, dish_name=dish.name, restaurant_id=restaurant.restaurant_id,
                restaurant_name=restaurant.restaurant_name, price=dish.price, eta_minutes=dish.eta_minutes,
                rating=dish.rating, spice_level=dish.spice_level, veg_type=dish.veg_type,
                jain_friendly=dish.jain_friendly, reason=reason,
            )))

    ranked.sort(key=lambda candidate: candidate[0], reverse=True)
    unique: dict[tuple[DishType, str], Suggestion] = {}
    for _, dish_key, suggestion in ranked:
        unique.setdefault((suggestion.veg_type, dish_key), suggestion)
    options = list(unique.values())
    suggestions = options[:limit]
    nonveg_fallback = False
    if user.diet == "nonveg" and options:
        vegetarian = next((option for option in options if option.veg_type == "veg"), None)
        nonvegetarian = next((option for option in options if option.veg_type == "nonveg"), None)
        nonveg_fallback = nonvegetarian is None
        if limit >= 2 and vegetarian is not None and nonvegetarian is not None:
            # Reserve a card for each type when both are eligible, then use the highest-ranked remaining dish.
            selected = {vegetarian.dish_id, nonvegetarian.dish_id}
            remaining = [option.dish_id for option in options if option.dish_id not in selected]
            selected.update(remaining[:limit - len(selected)])
            suggestions = [option for option in options if option.dish_id in selected]
    return WelcomeRecommendations(city=user.city, meal_period=meal_period, weather=weather, suggestions=suggestions,
                                  nonveg_fallback=nonveg_fallback, eta_limit_minutes=max_eta_minutes)
