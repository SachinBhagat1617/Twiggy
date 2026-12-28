from datetime import UTC, datetime, timedelta
from typing import Annotated, Literal
from uuid import UUID

import jwt
from pydantic import BaseModel, Field, StringConstraints, ValidationError

from .chat_catalogue import ShownDish
from .models import MAX_DISH_CARDS


_ISSUER = "twiggy-genie"
_AUDIENCE = "genie-dish-add"


class PendingDishAddConfirmation(BaseModel):
    proof: Annotated[str, StringConstraints(min_length=1, max_length=131_072)]


class DishAddPrompt(BaseModel):
    kind: Literal["clarify", "needs_confirmation"]
    options: Annotated[tuple[ShownDish, ...], Field(min_length=1, max_length=MAX_DISH_CARDS)]
    cart_id: UUID
    cart_revision: Annotated[int, Field(ge=0)]


def sign_dish_add(prompt: DishAddPrompt, subject: str, signing_key: bytes) -> str:
    return jwt.encode({
        "iss": _ISSUER,
        "aud": _AUDIENCE,
        "sub": subject,
        "exp": datetime.now(UTC) + timedelta(minutes=5),
        "prompt": prompt.model_dump(mode="json", exclude_none=True),
    }, signing_key, algorithm="HS256")


def verified_dish_add(proof: str, subject: str, signing_key: bytes) -> DishAddPrompt | None:
    try:
        claims = jwt.decode(proof, signing_key, algorithms=["HS256"], issuer=_ISSUER, audience=_AUDIENCE,
                            options={"require": ["iss", "aud", "sub", "exp", "prompt"]})
        if claims["sub"] == subject:
            return DishAddPrompt.model_validate(claims["prompt"])
    except (jwt.InvalidTokenError, ValidationError):
        return None
    return None
