import re
from datetime import UTC, datetime
from typing import Any
from uuid import UUID

import jwt
from fastmcp.server.auth import AccessToken, TokenVerifier
from pydantic import AwareDatetime, BaseModel, ValidationError

from .commerce import Commerce, CommerceError


PERSONAL_TOKEN = re.compile(r"twg_mcp_[A-Za-z0-9_-]{43}")
PROFILE_EDIT_SCOPE = "twiggy:profile:edit"


class McpSession(BaseModel):
    userId: UUID
    expiresAt: AwareDatetime


def user_claims(token: str, signing_key: bytes, audience: str) -> dict[str, Any]:
    claims = jwt.decode(
        token,
        signing_key,
        algorithms=["HS256"],
        issuer="twiggy-user",
        audience=audience,
        options={"require": ["iss", "aud", "sub", "exp"]},
    )
    try:
        subject = claims["sub"]
        if str(UUID(subject)) != subject:
            raise ValueError("Expected canonical UUID")
    except (TypeError, ValueError, AttributeError) as exc:
        raise jwt.InvalidTokenError("Invalid Twiggy account ID") from exc
    return claims


class TwiggyVerifier(TokenVerifier):
    def __init__(self, signing_key: bytes, commerce: Commerce):
        super().__init__()
        self.signing_key = signing_key
        self.commerce = commerce

    async def verify_token(self, token: str) -> AccessToken | None:
        if PERSONAL_TOKEN.fullmatch(token):
            return await self.verify_personal_token(token)
        try:
            claims = user_claims(token, self.signing_key, "twiggy-mcp")
        except jwt.InvalidTokenError:
            return None
        audiences = claims["aud"]
        can_edit_profile = isinstance(audiences, list) and "twiggy-commerce" in audiences
        return AccessToken(
            token=token,
            client_id=claims["sub"],
            scopes=[PROFILE_EDIT_SCOPE] if can_edit_profile else [],
            expires_at=int(claims["exp"]),
        )

    async def verify_personal_token(self, token: str) -> AccessToken | None:
        try:
            data = await self.commerce.request(token, "GET", "/api/mcp/session")
            session = McpSession.model_validate(data)
        except (CommerceError, ValidationError):
            return None
        if session.expiresAt <= datetime.now(UTC):
            return None
        return AccessToken(
            token=token,
            client_id=str(session.userId),
            scopes=[PROFILE_EDIT_SCOPE],
            expires_at=int(session.expiresAt.timestamp()),
        )

