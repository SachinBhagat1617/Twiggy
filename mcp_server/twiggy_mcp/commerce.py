import re
from typing import Any

import httpx


class CommerceError(Exception):
    def __init__(self, status: int, code: str, message: str, *, data: dict[str, Any] | None = None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.data = data or {}


class Commerce:
    def __init__(self, base_url: str, *, transport: httpx.AsyncBaseTransport | None = None):
        self.client = httpx.AsyncClient(
            base_url=base_url,
            timeout=httpx.Timeout(35, connect=8),
            headers={"Accept": "application/json"},
            transport=transport,
        )

    async def close(self) -> None:
        await self.client.aclose()

    async def request(
        self,
        token: str | None,
        method: str,
        path: str,
        *,
        params: Any = None,
        body: dict[str, Any] | None = None,
        service_headers: dict[str, str] | None = None,
    ) -> Any:
        headers = dict(service_headers or {})
        if token:
            headers["Authorization"] = f"Bearer {token}"
        try:
            response = await self.client.request(method, path, params=params, json=body, headers=headers)
        except httpx.RequestError as exc:
            raise CommerceError(502, "COMMERCE_UNAVAILABLE", "The Twiggy commerce service is unavailable.") from exc

        try:
            data = response.json() if response.content else {}
        except ValueError:
            data = None
        if not response.is_success:
            raise _error(response.status_code, data)
        if not isinstance(data, (dict, list)):
            raise CommerceError(502, "INVALID_COMMERCE_RESPONSE", "Twiggy returned an unexpected response.")
        return data

    async def profile(self, token: str) -> dict[str, Any]:
        profile = await self.request(token, "GET", "/api/profile")
        if not isinstance(profile, dict):
            raise CommerceError(502, "INVALID_COMMERCE_RESPONSE", "Twiggy returned an unexpected profile.")
        return profile


def _error(status: int, data: Any) -> CommerceError:
    data = data if isinstance(data, dict) else {}
    code = data.get("code")
    if not isinstance(code, str) or not re.fullmatch(r"[A-Z][A-Z0-9_]{1,63}", code):
        code = f"COMMERCE_HTTP_{status}"
    message = data.get("message")
    if not isinstance(message, str) or not message.strip() or status >= 500:
        message = {
            400: "Twiggy rejected the request details.",
            401: "Your Twiggy token is invalid or expired.",
            403: "Twiggy denied access to this resource.",
            404: "Twiggy could not find this resource.",
            409: "The action conflicts with the current cart or order.",
        }.get(status, "Twiggy could not complete this request.")
    return CommerceError(status, code, message[:300], data=data)

