import re
import unicodedata
from typing import Literal, NamedTuple

from .models import Cart, LineItem, ResponseLanguage


_CART_VIEW = re.compile(
    r"(?:(?:show(?: me)?|view|check|list) (?:the |my )?cart"
    r"|(?:what(?:'s| is|s)|what do i have|what items (?:are|do i have)|"
    r"is there (?:anything|something)|do i have (?:anything|something)) in (?:the |te |my )?cart"
    r"|(?:mera )?cart (?:dikhao|mein kya hai)|cart)"
)
_CART_REMOVE = re.compile(
    r"(?:remove|delete) (.{1,160}?)(?: from (?:the |my )?cart)?"
)
_COMPOUND_REQUEST = re.compile(r"\b(?:and|then) (?:add|remove|delete|order|cancel|show|preview)\b")
_DISH_REFERENCE = re.compile(r"[\w][\w '&()./+-]{0,119}")
_NEW_REQUEST = re.compile(r"^(?:what|where|when|how|why|add|order|cancel|preview|search|find|show)\b")
_UNSPECIFIED = {"it", "that", "this", "that item", "this item", "the item", "that dish", "this dish", "the dish"}
_CLARIFY = "Which dish should I remove?"
_CLARIFY_HINGLISH = "कौन सी dish हटाऊँ?"
_QUANTITY_QUESTION = "Which dish and how many portions?"
_DISH_QUESTION = re.compile(r"Which dish should I set to ([0-9]{1,10}) portions?\?")
_PORTION_PREFIX = "How many portions of "
_QUANTITY_WORDS = {word: count for count, word in enumerate("zero one two three four five six seven eight nine ten".split())}
_COUNT = r"(?:[0-9]{1,10}|" + "|".join(_QUANTITY_WORDS) + r")"
_CHANGE_QUANTITY = r"(?:update|change|set|adjust) (?:the )?quantity"
_QUANTITY_REQUEST = re.compile(_CHANGE_QUANTITY + r"(?:(?: in (?:the |my )?cart)|(?: (?:of|for) (.{1,120})))?")
_SET_QUANTITY = re.compile(rf"(?:set|change|update|make) (?:the quantity (?:of|for) )?(.{{1,120}}?) to ({_COUNT})")
_MAKE_IT = re.compile(rf"make (it|that) ({_COUNT})")
_NAMED_COUNT = re.compile(rf"(.{{1,120}}?) to ({_COUNT})")
_PORTION_COUNT = re.compile(rf"(?:to )?({_COUNT})(?: portions?)?")
_ETA_LIMIT = r"(?:(?:my|the|this) )?(?:cart(?:'s)? )?(?:(?:max(?:imum)? )?(?:eta|delivery time|delivery eta|delivery) limit|max(?:imum)? (?:eta|delivery time))"
_ETA_READ = re.compile(rf"(?:(?:what(?:'s| is)|show(?: me)?|check|read) )?{_ETA_LIMIT}")
_ETA_SET = re.compile(rf"(?:set|change|update|increase|raise|lower|reduce) {_ETA_LIMIT}(?: (?:to|at) (.+))?")
_ETA_CLEAR = re.compile(rf"(?:clear|remove|reset) {_ETA_LIMIT}")
_ETA_MINUTES = re.compile(r"([0-9]{1,10})(?: ?(?:minutes?|mins?|m))?")
_CART_REJECTIONS = {
    "BUDGET_EXCEEDED": "That change would put the cart over its budget. Try a lower quantity.",
    "ETA_EXCEEDED": "The cart would exceed its delivery time limit. Say ‘What is my ETA limit?’ or change it in your cart.",
    "ALLERGEN_CONFLICT": "A dish in this cart contains an allergen you avoid. Remove that dish before increasing the quantity.",
    "DIET_CONFLICT": "A dish in this cart conflicts with your saved diet. Remove that dish before increasing the quantity.",
    "RESTAURANT_CLOSED": "This restaurant is closed. You can still remove items from your cart.",
    "CART_ITEM_NOT_FOUND": "That dish is no longer in your cart. Choose a dish from the updated cart.",
    "CART_CHANGED": "The cart changed. Check the updated quantities and try again.",
    "INVALID_QUANTITY": "Choose a positive whole number of portions.",
    "DELIVERY_LOCATION_REQUIRED": "Paste your map pin’s coordinates in chat and confirm the delivery point, then try again.",
}


class CartIntent(NamedTuple):
    action: Literal["view", "remove", "set_quantity"]
    dish: str = ""
    quantity: int | None = None


class EtaLimitIntent(NamedTuple):
    action: Literal["read", "update", "clarify"]
    minutes: int | None = None


def eta_limit_intent(message: str) -> EtaLimitIntent | None:
    text = _normal(message).rstrip(".!?। ").removeprefix("please ").removesuffix(" please")
    if _ETA_READ.fullmatch(text):
        return EtaLimitIntent("read")
    if _ETA_CLEAR.fullmatch(text):
        return EtaLimitIntent("update")
    if match := _ETA_SET.fullmatch(text):
        value = match[1] or ""
        if value in {"none", "no limit", "unlimited"}:
            return EtaLimitIntent("update")
        if (amount := _ETA_MINUTES.fullmatch(value)) and int(amount[1]) <= 2_147_483_647:
            return EtaLimitIntent("update", int(amount[1]))
        return EtaLimitIntent("clarify")
    return None


def eta_limit_reply(cart: Cart, language: ResponseLanguage | None, *, updated: bool = False) -> str:
    limit = cart.constraints.max_eta_minutes
    if language == "hi-IN":
        if limit is None:
            return "Cart की ETA limit हटा दी गई है।" if updated else "आपके current cart की कोई ETA limit नहीं है।"
        return f"आपके current cart की ETA limit {limit} मिनट है।"
    if updated:
        return ("Removed the delivery time limit for your cart." if limit is None
                else f"Set your cart’s delivery time limit to {limit} minutes.")
    if limit is None:
        return "Your current cart has no delivery time limit. Say ‘Set my ETA limit to 45 minutes’ to add one."
    estimate = f" Its current delivery estimate is {cart.eta_minutes} minutes." if cart.eta_minutes is not None else ""
    return f"Your current cart has a {limit}-minute delivery time limit.{estimate} You can change or clear it in your cart."


def cart_intent(message: str, last_reply: str = "", *, affirmative: bool = False) -> CartIntent | None:
    text = _normal(message).rstrip(".!?। ").removeprefix("please ").removesuffix(" please")
    if _CART_VIEW.fullmatch(text):
        return CartIntent("view")
    if (match := _CART_REMOVE.fullmatch(text)) and not _COMPOUND_REQUEST.search(text):
        target = match[1]
        if target not in {"order", "my order", "the order", "account", "my account"}:
            return CartIntent("remove", target)
    if not _COMPOUND_REQUEST.search(text):
        if match := _SET_QUANTITY.fullmatch(text) or _MAKE_IT.fullmatch(text):
            dish = "" if match[1] in _UNSPECIFIED else match[1]
            return CartIntent("set_quantity", dish, _parse_count(match[2]))
        if match := _QUANTITY_REQUEST.fullmatch(text):
            return CartIntent("set_quantity", match[1] or "it")
        if last_reply.startswith(_PORTION_PREFIX) and last_reply.endswith("?"):
            if match := _PORTION_COUNT.fullmatch(text):
                return CartIntent("set_quantity", last_reply[len(_PORTION_PREFIX):-1], _parse_count(match[1]))
            if affirmative:
                return CartIntent("set_quantity", last_reply[len(_PORTION_PREFIX):-1])
        dish_question = _DISH_QUESTION.match(last_reply)
        if last_reply.startswith(_QUANTITY_QUESTION) or dish_question:
            quantity = _parse_count(dish_question[1]) if dish_question else None
            if match := _NAMED_COUNT.fullmatch(text):
                return CartIntent("set_quantity", match[1], _parse_count(match[2]))
            if match := _PORTION_COUNT.fullmatch(text):
                return CartIntent("set_quantity", quantity=_parse_count(match[1]))
            if affirmative:
                return CartIntent("set_quantity", quantity=quantity)
            if _DISH_REFERENCE.fullmatch(text) and not _NEW_REQUEST.match(text):
                return CartIntent("set_quantity", text, quantity)
    if last_reply.startswith((_CLARIFY, _CLARIFY_HINGLISH)):
        if affirmative:
            return CartIntent("remove")
        if _DISH_REFERENCE.fullmatch(text) and not _NEW_REQUEST.match(text):
            return CartIntent("remove", text)
    return None


def matching_cart_items(items: list[LineItem], target: str) -> list[LineItem]:
    if target in _UNSPECIFIED:
        return items
    name = _words(target.removeprefix("the "))
    if not name:
        return []
    exact = [item for item in items if name in {_words(item.dish_id), _words(item.name or "")}]
    return exact or [item for item in items if f" {name} " in f" {_words(item.name or '')} "]


def cart_summary(cart: Cart, language: ResponseLanguage | None, *, updated: bool = False) -> str:
    if not cart.items:
        return "आपका cart खाली है।" if language == "hi-IN" else "Your cart is empty."
    place = f" from {cart.restaurant_name}" if cart.restaurant_name else ""
    header = "आपके cart में ये dishes हैं।" if language == "hi-IN" else f"Your cart has these items{place}."
    if updated:
        header = "आपका cart update हो गया है।" if language == "hi-IN" else f"Your updated cart{place}."
    lines = [f"• {item.quantity} × {item.name or item.dish_id}" for item in cart.items]
    if cart.pricing_available and cart.total is not None:
        lines.append(f"Total ₹{cart.total:,.2f}.")
    else:
        lines.append("The cart total is currently unavailable.")
    return "\n".join([header, *lines])


def removal_question(items: list[LineItem], language: ResponseLanguage | None) -> str:
    question = _CLARIFY_HINGLISH if language == "hi-IN" else _CLARIFY
    choices = "\n".join(f"• {item.name or item.dish_id}" for item in items)
    instruction = "जिस dish को हटाना है, उसका नाम भेजें।" if language == "hi-IN" else "Reply with the dish name."
    return f"{question}\n{choices}\n{instruction}"


def quantity_question(items: list[LineItem], quantity: int | None = None) -> str:
    if len(items) == 1 and quantity is None:
        item = items[0]
        return f"{_PORTION_PREFIX}{item.name or item.dish_id}?"
    choices = "\n".join(f"• {item.name or item.dish_id}" for item in items)
    if quantity is not None:
        unit = "portion" if quantity == 1 else "portions"
        return f"Which dish should I set to {quantity} {unit}?\n{choices}\nReply with the dish name."
    return f"{_QUANTITY_QUESTION}\n{choices}\nReply with a dish name and quantity, such as ‘{items[0].name or items[0].dish_id} to 2’."


def cart_action_error(content: object) -> str:
    for code in re.findall(r"\b([A-Z][A-Z0-9_]+):", str(content)):
        if code in _CART_REJECTIONS:
            return _CART_REJECTIONS[code]
    return "Twiggy couldn’t apply that cart action. Review the current cart and try again."


def _parse_count(value: str) -> int:
    return int(value) if value.isdecimal() else _QUANTITY_WORDS[value]


def _normal(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).casefold().replace("’", "'").split())


def _words(value: str) -> str:
    return " ".join(re.findall(r"[^\W_]+", _normal(value)))
