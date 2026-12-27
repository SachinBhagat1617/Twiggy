from datetime import UTC, datetime, timedelta
from typing import Annotated, Any
from uuid import UUID

import jwt
from pydantic import BaseModel, Field, StringConstraints, ValidationError

from .chat_catalogue import SelectedCartLimits
from .models import Cart, CatalogueId, Menu


_ISSUER = "twiggy-genie"
_AUDIENCE = "genie-cart-replacement"


class PendingCartReplacement(BaseModel):
    proof: Annotated[str, StringConstraints(min_length=1, max_length=4096)]


class CartBatch(BaseModel):
    expectedCartId: UUID
    expectedRevision: Annotated[int, Field(ge=0)]
    restaurantId: CatalogueId
    dishIds: Annotated[list[CatalogueId], Field(min_length=1, max_length=12)]
    constraints: SelectedCartLimits | None = None

    def request_body(self, *, replace: bool) -> dict[str, Any]:
        body = self.model_dump(mode="json", by_alias=True, exclude_none=True)
        if self.constraints and self.constraints.budget_cap is not None:
            body["constraints"]["budgetCap"] = float(self.constraints.budget_cap)
        return {**body, "replace": replace}


def create_replacement_confirmation(
    batch: CartBatch, cart: Cart, menu: Menu, subject: str, signing_key: bytes,
) -> dict[str, Any]:
    expiry = datetime.now(UTC) + timedelta(minutes=5)
    proof = jwt.encode({
        "iss": _ISSUER,
        "aud": _AUDIENCE,
        "sub": subject,
        "exp": expiry,
        "batch": batch.model_dump(mode="json", by_alias=True, exclude_none=True),
    }, signing_key, algorithm="HS256")
    names = {dish.dish_id: dish.name for dish in menu.dishes}
    return {
        "proof": proof,
        "expiresAt": expiry.isoformat(),
        "fromRestaurant": cart.restaurant_name or "your current restaurant",
        "toRestaurant": menu.restaurant_name,
        "dishes": [{"name": names[dish_id], "quantity": 1} for dish_id in batch.dishIds],
    }


def verified_replacement(proof: str, subject: str, signing_key: bytes) -> CartBatch | None:
    try:
        claims = jwt.decode(proof, signing_key, algorithms=["HS256"], issuer=_ISSUER, audience=_AUDIENCE,
                            options={"require": ["iss", "aud", "sub", "exp", "batch"]})
        if claims["sub"] == subject:
            return CartBatch.model_validate(claims["batch"])
    except (jwt.InvalidTokenError, ValidationError):
        return None
    return None
