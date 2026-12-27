"""Parse bounded, unambiguous food requests into catalogue filters."""

import re
import unicodedata
from dataclasses import dataclass
from decimal import Decimal
from typing import Literal

from .guardrails import should_offer_weather_tool
from .models import Diet, DishType
from .recommendations import BREAKFAST_FOODS, SNACK_FOODS


Category = Literal["dessert", "meal", "breakfast", "snack"]

_ORDER = re.compile(
    r"^(?:order(?: me)?|get me|bring me|give me|i want|i would like|i'd like)\s+"
)
_DISCOVER = re.compile(r"^(?:(?:find|show|suggest|recommend|list)(?: me)?|look for)\s+")
_POLITE_REQUEST = re.compile(r"^(?:can|could|would) you (?:please )?")
_PURPOSE = re.compile(r"(?:\s+for\s+(?:the\s+)?(?:office|team|family|party|group))$")
_RECOMMENDATION = re.compile(
    r"[, ]+(?:whatever|anything|something) (?:they|you) (?:recommend|suggest)(?: there)?$"
)
_MEAL = re.compile(r"(?:food|breakfast|lunch|dinner|supper|meal|snack)s?")
_DESSERT = re.compile(r"(?:desserts?|sweets?|something sweet)")
_CUISINE = re.compile(
    r"(south indian|north indian|chinese|street food|seafood|biryani|healthy)"
    r"(?: (?:food|cuisine|options|breakfast|lunch|dinner|meal))?"
)
_AMBIGUOUS = re.compile(r"(?:something|anything)(?: (?:nice|good|tasty|to eat))?|(?:food|something to eat)")
_DIETS: dict[str, Diet] = {
    "jain": "jain",
    "vegetarian": "veg",
    "veg": "veg",
    "eggetarian": "eggetarian",
    "nonveg": "nonveg",
    "non veg": "nonveg",
    "non vegetarian": "nonveg",
}
_DIET = re.compile(r"\b(?:i am |i'm )?(jain|non[- ]?vegetarian|non[- ]?veg|vegetarian|veg|eggetarian)\b")
_LIGHT = re.compile(r"\b(?:light|lighter)\b")
_SPICE = re.compile(r"\b((?:no|not) spicy|non[- ]spicy|mild|(?:very |extra )?spicy)\b")
_ETA = re.compile(
    r"\b(?:(?:that )?(?:arrives?|deliver(?:ed|y)?)\s+)?"
    r"(?:within|in|under)\s+([0-9]{1,6})\s*(?:minutes?|mins?)\b"
)
_BUDGET = re.compile(
    r"\b(?:under|below|less than|within|up to|at most|budget(?: of)?|maximum(?: of)?)"
    r"\s*(?:₹\s*|(?:inr|rs\.?)\s*)?"
    r"([0-9]{1,10}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?)(?:\s*(?:rupees?|inr))?(?![\w.]|,[0-9])"
)
_ALLERGENS = {
    "milk": "dairy",
    "dairy": "dairy",
    "egg": "egg",
    "eggs": "egg",
    "gluten": "gluten",
    "peanut": "peanut",
    "peanuts": "peanut",
    "moongfali": "peanut",
    "shellfish": "shellfish",
    "soy": "soy",
    "soya": "soy",
    "tree nut": "tree_nut",
    "tree nuts": "tree_nut",
    "tree-nut": "tree_nut",
    "tree-nuts": "tree_nut",
    "tree_nut": "tree_nut",
    "tree_nuts": "tree_nut",
}
_ALLERGEN = r"(?:" + "|".join(map(re.escape, sorted(_ALLERGENS, key=len, reverse=True))) + r")"
_EXCLUSION = re.compile(
    rf"\b(?:(?:no|without|avoid|excluding|(?:i am |i'm )?allergic to)\s+"
    rf"(?P<allergens>{_ALLERGEN}(?:\s*(?:,\s*(?:and\s+)?| and\s+| or\s+){_ALLERGEN})*)"
    rf"|(?P<free>{_ALLERGEN})[- ]free)\b"
)
_ALLERGEN_WORD = re.compile(rf"\b{_ALLERGEN}\b")
# These words denote dish families, not specific products. The tool resolves the actual name.
_FOOD = re.compile(
    r"\b(?:biryani|rice|curry|curries|masala|dosa|idli|upma|paratha|roti|naan|thali|bhature|bhaji|"
    r"roll|vada|puri|chaat|chikki|parfait|pulao|dal|khichdi|noodle|manchurian|chow mein|"
    r"cutlet|soup|salad|bowl|chicken|paneer|prawn|prawns|mutton|fish|crab|kebab|burger|pizza|"
    r"pasta|wrap|tikka|lassi|sandwich|sandwiches|bhel|pav|sambar)(?:s)?\b"
)
_SWEET = re.compile(
    r"\b(?:brownies?|cakes?|cheesecakes?|cookies?|custards?|desserts?|doughnuts?|donuts?|gulab jamun|halwa|"
    r"ice[- ]cream|jalebi|kheer|kulfi|laddu|laddoo|mishti doi|mousse|pastr(?:y|ies)|peanut chikki|"
    r"puddings?|rabri|rasgulla|rasmalai|shrikhand|sundae)\b",
    re.IGNORECASE,
)
_DRINK = re.compile(
    r"\b(?:beverage|chai|coffee|juice|lassi|milkshake|smoothie|soda|tea)s?\b", re.IGNORECASE
)
_WORDS_TO_QUANTITY = {
    "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6,
    "seven": 7, "eight": 8, "nine": 9, "ten": 10, "eleven": 11, "twelve": 12,
    "dozen": 12, "half a dozen": 6,
}
_QUANTITY = r"(?:[1-9][0-9]{0,8}|" + "|".join(_WORDS_TO_QUANTITY) + r")"
_COUNTED_OPTIONS = re.compile(
    rf"^({_QUANTITY}) (?:dishes|dish|options?|recommendations?|suggestions?)(?: to (?:order|try|choose from))?$"
)
_QUANTITY_PREFIX = re.compile(rf"^({_QUANTITY})(?:\s*[x×]\s*|\s+(?:(?:portions?|servings?) of )?)(.+)")
_QUANTITY_SUFFIX = re.compile(rf"\s+for\s+({_QUANTITY})(?:\s+people)?$")
_PLURAL_DISH = re.compile(r"\b(biryani|dosa|idli|paratha|pulao|roll|burger|pizza|tikka|wrap)s\b")
_LEADING_QUESTION = re.compile(r"^(?:what|why|where|when|who|how|can|should|could|tell|describe)\b")
_UNHANDLED = re.compile(
    r"\b(?:and|or|but|then|also|except|without|no|avoid|excluding|allergic|somewhere|"
    r"in|near|between|instead|swap|replace|remove|change|usual|favorite|favourite|"
    r"yesterday|today|tomorrow|tonight|free|weather|open|close|deliver|closed|"
    r"under|over|minutes|hours|budget|after|before|less|more|only|not|"
    r"with|for|by|nearest|cart|checkout|recipe|dollars?|cents?)\b"
)
_NAME = re.compile(r"^[\w][\w '&().-]{0,119}$")


@dataclass(frozen=True)
class CatalogueIntent:
    action: Literal["discover", "prepare", "clarify", "recommend"]
    query: str | None = None
    restaurant_name: str | None = None
    cuisine: str | None = None
    diet: Diet | None = None
    veg_type: DishType | None = None
    exclude_allergens: tuple[str, ...] = ()
    max_total: Decimal | None = None
    max_eta_minutes: int | None = None
    min_spice: int | None = None
    max_spice: int | None = None
    quantity: int = 1
    category: Category | None = None
    light: bool = False
    result_count: int | None = None


def parse_catalogue_intent(message: str) -> CatalogueIntent | None:
    """Return a single action only when the request's significant terms are understood."""
    if len(message) > 300 or should_offer_weather_tool(message):
        return None
    text = unicodedata.normalize("NFKC", message).casefold().replace("’", "'")
    text = " ".join(text.split()).strip(" ,.!?").removeprefix("please ").removesuffix(" please")
    polite = _POLITE_REQUEST.match(text)
    if polite:
        text = text[polite.end():]
    order = _ORDER.match(text)
    discover = _DISCOVER.match(text)
    if verb := order or discover:
        text = text[verb.end():]
    if not text or _LEADING_QUESTION.match(text) or any(mark in text for mark in (";", "?", "!", "://")):
        return None

    restaurant_name = None
    if text.startswith("from ") or " from " in text:
        text = _RECOMMENDATION.sub("", text)
        text, restaurant = (text.split(" from ", 1) if " from " in text else ("", text[5:]))
        restaurant_name, _, filters = restaurant.partition(",")
        restaurant_name = restaurant_name.strip()
        if not _NAME.fullmatch(restaurant_name) or _UNHANDLED.search(restaurant_name):
            return None
        text = f"{text} {filters}".strip()

    eta_values = [int(value) for value in _ETA.findall(text)]
    text = _ETA.sub(" ", text)
    budgets = [Decimal(value.replace(",", "")) for value in _BUDGET.findall(text)]
    text = _BUDGET.sub(" ", text)
    if budgets and max(budgets) >= Decimal("10000000000"):
        return None

    exclusions = {
        _ALLERGENS[name]
        for match in _EXCLUSION.finditer(text)
        for name in _ALLERGEN_WORD.findall(match["allergens"] or match["free"])
    }
    text = _EXCLUSION.sub(" ", text)
    diets = {_DIETS[name.replace("-", " ").replace("nonvegetarian", "non vegetarian")] for name in _DIET.findall(text)}
    if len(diets) > 1:
        return None
    diet = next(iter(diets), None)
    text = _DIET.sub(" ", text)

    spice = _SPICE.findall(text)
    positive_spice = [4 if " " in term else 3 for term in spice if term in ("spicy", "very spicy", "extra spicy")]
    negative_spice = [2 if term == "mild" else 0 for term in spice if term not in ("spicy", "very spicy", "extra spicy")]
    if positive_spice and negative_spice:
        return None
    text = _SPICE.sub(" ", text)
    light = bool(_LIGHT.search(text))
    text = _clean(_LIGHT.sub(" ", text))

    counted = _COUNTED_OPTIONS.fullmatch(text)
    result_count = _parse_quantity(counted[1]) if counted else None
    if polite and result_count is None:
        return None
    text, quantity = ("", 1) if result_count is not None else _extract_quantity(text)
    if quantity is None:
        return None
    if quantity > 1:
        text = _PURPOSE.sub("", text)
    text = _clean(text)
    if _UNHANDLED.search(text) or "," in text:
        return None
    cuisine = None
    category = None
    query = None
    if not text or _AMBIGUOUS.fullmatch(text):
        if result_count is None and not (diet or exclusions or budgets or eta_values or spice or restaurant_name):
            return CatalogueIntent("clarify") if text or order else None
    elif _DESSERT.fullmatch(text):
        category = "dessert"
    elif text == "breakfast":
        if not (diet or exclusions or budgets or eta_values or spice or restaurant_name):
            return None
        category = "breakfast"
    elif _MEAL.fullmatch(text):
        if text in ("snack", "snacks"):
            category = "snack"
        elif text != "food":
            category = "meal"
    elif match := _CUISINE.fullmatch(text):
        cuisine = match[1]
    elif _NAME.fullmatch(text) and (_FOOD.search(text) or _SWEET.search(text)):
        query = _PLURAL_DISH.sub(r"\1", text).replace("curries", "curry").replace("sandwiches", "sandwich")
    else:
        return None

    if result_count is not None:
        action = "discover" if diet or budgets or eta_values or spice or exclusions or restaurant_name or light else "recommend"
    else:
        action = "prepare" if order or (not discover and query is not None) else "discover"
    return CatalogueIntent(
        action=action,
        query=query,
        restaurant_name=restaurant_name,
        cuisine=cuisine,
        diet=diet,
        veg_type="nonveg" if diet == "nonveg" else None,
        exclude_allergens=tuple(sorted(exclusions)),
        max_total=min(budgets, default=None),
        max_eta_minutes=min(eta_values, default=None),
        min_spice=max(positive_spice, default=None),
        max_spice=min(negative_spice, default=None),
        quantity=quantity,
        category=category,
        light=light,
        result_count=result_count,
    )


def matches_dish_category(name: str, category: Category | None) -> bool:
    """Use menu-name categories only where the user requested a dessert or meal."""
    if category == "dessert":
        return bool(_SWEET.search(name))
    if category == "breakfast":
        return bool(BREAKFAST_FOODS.search(name.casefold()))
    if category == "snack":
        return bool(SNACK_FOODS.search(name.casefold()))
    if category == "meal":
        return not (_SWEET.search(name) or _DRINK.search(name))
    return True


def _clean(text: str) -> str:
    text = " ".join(text.split()).strip(" ,.")
    return re.sub(r"^(?:a|an|some|any)\s+", "", text)


def _extract_quantity(text: str) -> tuple[str, int | None]:
    leading = _QUANTITY_PREFIX.match(text)
    trailing = _QUANTITY_SUFFIX.search(text)
    if leading and trailing:
        return text, None
    if leading:
        return leading[2], _parse_quantity(leading[1])
    if trailing:
        return text[:trailing.start()], _parse_quantity(trailing[1])
    return text, 1


def _parse_quantity(value: str) -> int:
    return int(value) if value.isdecimal() else _WORDS_TO_QUANTITY[value]
