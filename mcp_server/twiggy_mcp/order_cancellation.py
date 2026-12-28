import re
from datetime import UTC, datetime, timedelta
from typing import Annotated, Any
from uuid import UUID

import jwt
from pydantic import BaseModel, StringConstraints

from .order_history import OwnedOrder


_ISSUER = "twiggy-genie"
_AUDIENCE = "genie-order-cancellation"
_ORDER_ID = r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"
CANCEL_REQUEST = re.compile(
    rf"(?:(?:please\s+)?(?:(?:can|could|would) you (?:please )?|i (?:want|need|would like) to )?"
    rf"cancel (?:my |this |the |latest )?order(?:\s+#?(?P<order_id>{_ORDER_ID}))?"
    r"|(?:mera|yeh) order cancel (?:karo|kar do)|मेरा ऑर्डर (?:कैंसल|रद्द) (?:करो|कर दो))"
    r"(?: please)?\s*[.!?।]*", re.IGNORECASE,
)
CONFIRM_CANCELLATION = re.compile(r"(?:confirm cancellation|yes,? cancel (?:it|the order))[.!?।]*", re.IGNORECASE)


class PendingOrderCancellation(BaseModel):
    proof: Annotated[str, StringConstraints(min_length=1, max_length=1500)]


def create_cancellation_confirmation(order: OwnedOrder, subject: str, signing_key: bytes) -> dict[str, Any]:
    expiry = datetime.now(UTC) + timedelta(minutes=5)
    proof = jwt.encode({
        "iss": _ISSUER,
        "aud": _AUDIENCE,
        "sub": subject,
        "exp": expiry,
        "order_id": str(order.order_id),
    }, signing_key, algorithm="HS256")
    return {
        "proof": proof,
        "expiresAt": expiry.isoformat(),
        "orderId": str(order.order_id),
        "restaurantName": order.restaurant_name,
        "total": order.total,
        "dishes": [{"name": item.name or item.dish_id, "quantity": item.quantity} for item in order.items],
    }


def verified_cancellation(proof: str, subject: str, signing_key: bytes) -> UUID | None:
    try:
        claims = jwt.decode(proof, signing_key, algorithms=["HS256"], issuer=_ISSUER, audience=_AUDIENCE,
                            options={"require": ["iss", "aud", "sub", "exp", "order_id"]})
        if claims["sub"] == subject and isinstance(claims["order_id"], str):
            return UUID(claims["order_id"])
    except (jwt.InvalidTokenError, ValueError):
        return None
    return None
