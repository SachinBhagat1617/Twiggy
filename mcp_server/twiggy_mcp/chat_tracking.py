import re

from .models import ResponseLanguage
from .order_history import ACTIVE_STATUSES, OwnedOrder


_TRACKING = re.compile(
    r"(?:(?:where is|where['’]s) (?:my |the )?(?:latest |current |active )?order"
    r"|(?:(?:can|could) you |please )?(?:track|check) (?:my |the )?(?:latest |current |active )?order(?: status)?"
    r"|(?:(?:my |latest |current )?order status|(?:what is |what['’]s )?(?:the )?status of (?:my |the )?order)"
    r"|(?:has my order arrived|is my order out for delivery|when will my order arrive))"
    r"(?: please)?\s*[.!?]*", re.IGNORECASE,
)
_HINGLISH_TRACKING = re.compile(
    r"(?:(?:mera|mere) order (?:(?:kahaan?|kahan|kidhar) hai|(?:ka )?status (?:batao|bataiye))"
    r"|मेरा (?:ऑर्डर|order) कहाँ है|मेरे (?:ऑर्डर|order) का status बताओ)\s*[.!?।]*", re.IGNORECASE,
)
_STATUS_MESSAGES = {
    "PLACED": ("has been placed", "place हो गया है"),
    "ACCEPTED": ("has been accepted by the restaurant", "accept हो गया है"),
    "PREPARING": ("is being prepared", "तैयार हो रहा है"),
    "OUT_FOR_DELIVERY": ("is out for delivery", "delivery के लिए निकल चुका है"),
    "DELIVERED": ("has been delivered", "deliver हो गया है"),
    "CANCELLED": ("has been cancelled", "cancel हो गया है"),
}


def is_order_tracking_request(message: str) -> bool:
    return bool(_TRACKING.fullmatch(message) or _HINGLISH_TRACKING.fullmatch(message))


def latest_order(orders: list[OwnedOrder]) -> OwnedOrder | None:
    """Order history is sorted by most recently placed first."""
    return next((order for order in orders if order.status in ACTIVE_STATUSES), orders[0] if orders else None)


def tracking_message(order: OwnedOrder | None, message: str, language: ResponseLanguage | None) -> str:
    hinglish = language == "hi-IN" or (language is None and _HINGLISH_TRACKING.fullmatch(message) is not None)
    if order is None:
        return ("आपके Twiggy account में अभी कोई order नहीं है।" if hinglish else
                "I couldn't find any orders on your Twiggy account.")

    english, hindi = _STATUS_MESSAGES[order.status]
    eta = order.delivery.remaining_eta_minutes
    if hinglish:
        text = f"आपका latest {'active ' if order.status in ACTIVE_STATUSES else ''}order {hindi}।"
        return f"{text} Delivery का अनुमान {eta} मिनट है।" if eta is not None and eta > 0 else text

    label = "latest active order" if order.status in ACTIVE_STATUSES else "latest order"
    text = f"Your {label} {english}."
    if eta is not None and eta > 0:
        text += f" The estimated time remaining is {eta} {'minute' if eta == 1 else 'minutes'}."
    return text
