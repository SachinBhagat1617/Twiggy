import asyncio
import logging
import re
from datetime import datetime
from typing import Annotated, Any, Literal
from uuid import UUID

from pydantic import Field, StringConstraints, TypeAdapter, ValidationError

from .commerce import Commerce, CommerceError
from .models import WireModel


logger = logging.getLogger(__name__)
SUMMARY_PATH = "/api/chat-summaries"
RECENT_ORDERS_PATH = "/api/orders/recent"
MAX_CONVERSATION_HINTS = 6
MAX_CONTEXT_HINTS = 8

PREFERENCE = re.compile(
    r"^(?:(?:please\s+)?remember\s+(?:that\s+)?)?"
    r"(?:i\s+(?:really\s+)?(?P<verb>usually\s+(?:order|get|eat)|(?:do\s+not|don['’]t)\s+like|"
    r"dislike|prefer|like|love|enjoy)\b\s+|"
    r"my\s+(?P<favorite>favou?rite(?:\s+(?:food|meal|dish|cuisine|restaurant))?|usual)\s+is\s+)"
    r"(?P<value>.+)$",
    re.IGNORECASE,
)
NEXT_CLAUSE = re.compile(
    r"[.!?;]\s+|\s+but\s+|(?:,\s*|\s+(?:and|then)\s+)(?:please\s+)?(?:order|add|find|show)\b",
    re.IGNORECASE,
)
TEMPORARY = re.compile(r"\b(?:today|tonight|right now|this time|for this order)\b", re.IGNORECASE)
SENSITIVE_OR_INSTRUCTION = re.compile(
    r"[\r\n@<>]|(?:\d[\s().-]*){5}|\b(?:address|phone|e-?mail|ignore|override|password|instructions?|"
    r"secret|(?:access|refresh) token|api\s*key|otp)\b",
    re.IGNORECASE,
)

HintKind = Annotated[str, StringConstraints(min_length=1, max_length=64)]
HintValue = Annotated[str, StringConstraints(min_length=1, max_length=160)]


class PreferenceHint(WireModel):
    kind: HintKind
    value: HintValue
    source: Literal["EXPLICIT", "INFERRED"]


class SavedSummary(WireModel):
    conversation_id: UUID
    summary_text: str
    preference_hints: Annotated[list[PreferenceHint], Field(max_length=20)]
    revision: int
    created_at: datetime
    updated_at: datetime


class OrderedDish(WireModel):
    dish_id: str
    name: str


class DeliveredOrder(WireModel):
    restaurant_id: str
    restaurant_name: str
    items: list[OrderedDish]


SUMMARIES = TypeAdapter(list[SavedSummary])
DELIVERED_ORDERS = TypeAdapter(list[DeliveredOrder])


def explicit_preference(message: str) -> PreferenceHint | None:
    """Read a durable food preference from a statement made in the current turn."""
    match = PREFERENCE.fullmatch(message.strip())
    if match is None:
        return None
    value = match["value"].strip(" .!?;\"“”")
    if not is_durable_food_preference(value):
        return None

    verb = re.sub(r"\s+", " ", (match["verb"] or "").casefold())
    favorite = (match["favorite"] or "").casefold()
    if verb.startswith("usually ") or favorite == "usual":
        kind = "usual"
    elif verb in {"dislike", "do not like", "don't like", "don’t like"}:
        kind = "dislike"
    else:
        kind = "like"
    return PreferenceHint(kind=kind, value=value, source="EXPLICIT")


def _usable_value(value: str) -> bool:
    return bool(value and len(value) <= 160 and not SENSITIVE_OR_INSTRUCTION.search(value))


def is_durable_food_preference(value: str) -> bool:
    return _usable_value(value) and not TEMPORARY.search(value) and not NEXT_CLAUSE.search(value)


def _describe(hint: PreferenceHint) -> str:
    phrase = {"like": "Likes", "dislike": "Dislikes", "usual": "Usually orders"}.get(hint.kind, hint.kind)
    return f"{phrase} {hint.value}"


class PreferenceMemory:
    def __init__(self, commerce: Commerce):
        self.commerce = commerce

    async def list_summaries(self, token: str) -> list[SavedSummary]:
        return SUMMARIES.validate_python(await self.commerce.request(token, "GET", SUMMARY_PATH))

    async def delete(self, token: str, conversation_id: UUID) -> None:
        await self.commerce.request(token, "DELETE", f"{SUMMARY_PATH}/{conversation_id}")

    async def context(self, token: str) -> dict[str, list[dict[str, Any]]]:
        saved, orders = await asyncio.gather(self._recent_summaries(token), self._recent_orders(token))
        return {"savedPreferences": [hint.model_dump() for hint in self._current_hints(saved)],
                "recentDeliveredOrders": orders}

    async def list_hints(self, token: str) -> list[str]:
        return [_describe(hint) for hint in self._current_hints(await self.list_summaries(token))]

    @staticmethod
    def _current_hints(saved: list[SavedSummary]) -> list[PreferenceHint]:
        hints: dict[str, PreferenceHint] = {}
        for summary in saved:
            for hint in reversed(summary.preference_hints):
                if _usable_value(hint.value):
                    hints.setdefault(hint.value.casefold(), hint)
                if len(hints) == MAX_CONTEXT_HINTS:
                    return list(hints.values())
        return list(hints.values())

    async def _recent_summaries(self, token: str) -> list[SavedSummary]:
        try:
            return await self.list_summaries(token)
        except (CommerceError, ValidationError) as exc:
            logger.info("Genie preference read unavailable (%s)", type(exc).__name__)
            return []

    async def _recent_orders(self, token: str) -> list[dict[str, Any]]:
        try:
            orders = DELIVERED_ORDERS.validate_python(await self.commerce.request(token, "GET", RECENT_ORDERS_PATH))
        except (CommerceError, ValidationError) as exc:
            logger.info("Genie order history unavailable (%s)", type(exc).__name__)
            return []

        return [
            order.model_copy(update={"items": order.items[:3]}).model_dump()
            for order in orders[:5]
        ]

    async def find_summary(self, token: str, conversation_id: UUID) -> SavedSummary | None:
        return next((item for item in await self.list_summaries(token) if item.conversation_id == conversation_id), None)

    async def save_hint(self, token: str, conversation_id: UUID, hint: PreferenceHint, expected_revision: int) -> None:
        current = await self.find_summary(token, conversation_id)
        revision = current.revision if current else 0
        if revision != expected_revision:
            raise CommerceError(409, "SUMMARY_REVISION_CONFLICT", "Your saved preferences changed. Ask Genie to review the update again.")
        previous = current.preference_hints if current else []
        other_hints = [entry for entry in previous if entry.value.casefold() != hint.value.casefold()]
        hints = [*other_hints[-(MAX_CONVERSATION_HINTS - 1):], hint]
        payload = {
            "summaryText": ". ".join(map(_describe, hints)) + ".",
            "preferenceHints": [entry.model_dump() for entry in hints],
            "revision": revision + 1,
        }
        await self.commerce.request(token, "PUT", f"{SUMMARY_PATH}/{conversation_id}", body=payload)
