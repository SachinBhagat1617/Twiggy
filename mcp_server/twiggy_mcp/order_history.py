import asyncio
import json
import time
from collections.abc import AsyncIterator, Awaitable, Callable
from typing import Annotated, Any, Literal
from uuid import UUID

import jwt
from fastapi import Depends, FastAPI, HTTPException, Query, Request, Response
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, TypeAdapter, ValidationError

from .auth import user_claims
from .commerce import Commerce, CommerceError
from .models import Delivery, Order


_NO_STORE = {"Cache-Control": "no-store"}
_ORDER_API = "/api/orders"
_POLL_SECONDS = 5
_STREAM_SECONDS = 60
_TERMINAL_STATUSES = {"DELIVERED", "CANCELLED"}
CANCELLABLE_STATUSES = {"PLACED", "ACCEPTED", "PREPARING"}
ACTIVE_STATUSES = CANCELLABLE_STATUSES | {"OUT_FOR_DELIVERY"}


class OwnedDelivery(Delivery):
    address_text: str | None = None


class OwnedOrder(Order):
    delivery: OwnedDelivery
    group_cart_id: UUID | None = None
    demo_advance_available: bool = False


class DemoAdvanceRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    expectedStatus: Literal["PLACED", "ACCEPTED", "PREPARING", "OUT_FOR_DELIVERY"]


_OWNED_ORDERS = TypeAdapter(list[OwnedOrder])


async def fetch_order_history(commerce: Commerce, token: str, *, page: int = 0, limit: int = 20) -> list[OwnedOrder]:
    data = await commerce.request(token, "GET", _ORDER_API, params={"page": page, "limit": limit})
    try:
        return _OWNED_ORDERS.validate_python(data)
    except ValidationError as exc:
        raise _invalid_order_response() from exc


async def fetch_owned_order(commerce: Commerce, token: str, order_id: UUID) -> OwnedOrder:
    data = await commerce.request(token, "GET", f"{_ORDER_API}/{order_id}")
    return _owned_order(data, order_id)


async def cancel_owned_order(commerce: Commerce, token: str, order_id: UUID) -> OwnedOrder:
    data = await commerce.request(token, "POST", f"{_ORDER_API}/{order_id}/cancel")
    order = _owned_order(data, order_id)
    if order.status != "CANCELLED":
        raise _invalid_order_response()
    return order


def register_order_routes(
    app: FastAPI, commerce: Commerce, signed_in: Callable[..., tuple[str, str]], signing_key: bytes,
) -> None:
    Identity = Annotated[tuple[str, str], Depends(signed_in)]

    @app.get("/genie/orders")
    async def history(
        identity: Identity, response: Response,
        page: Annotated[int, Query(ge=0, le=2_147_483_647)] = 0,
        limit: Annotated[int, Query(ge=1, le=50)] = 20,
    ) -> list[OwnedOrder]:
        response.headers.update(_NO_STORE)
        return await fetch_order_history(commerce, identity[0], page=page, limit=limit)

    @app.get("/genie/orders/{order_id}")
    async def status(order_id: UUID, identity: Identity, response: Response) -> OwnedOrder:
        response.headers.update(_NO_STORE)
        return await fetch_owned_order(commerce, identity[0], order_id)

    @app.post("/genie/orders/{order_id}/cancel")
    async def cancel(order_id: UUID, identity: Identity, response: Response) -> OwnedOrder:
        response.headers.update(_NO_STORE)
        return await cancel_owned_order(commerce, identity[0], order_id)

    @app.post("/genie/orders/{order_id}/demo/advance")
    async def advance_demo(order_id: UUID, step: DemoAdvanceRequest, identity: Identity, response: Response) -> OwnedOrder:
        response.headers.update(_NO_STORE)
        data = await commerce.request(
            identity[0], "POST", f"{_ORDER_API}/{order_id}/demo/advance", body=step.model_dump(),
        )
        return _owned_order(data, order_id)

    @app.get("/genie/orders/{order_id}/events")
    async def events(order_id: UUID, identity: Identity, request: Request) -> StreamingResponse:
        token = identity[0]
        try:
            expires_at = int(user_claims(token, signing_key, "twiggy-commerce")["exp"])
        except jwt.InvalidTokenError as exc:
            raise HTTPException(401, "Sign in to Twiggy to continue.", headers=_NO_STORE) from exc

        async def refresh() -> OwnedOrder:
            return await fetch_owned_order(commerce, token, order_id)

        first = await refresh()
        return StreamingResponse(
            _order_events(first, refresh, request.is_disconnected, expires_at),
            media_type="text/event-stream", headers={**_NO_STORE, "X-Accel-Buffering": "no"},
        )

async def _order_events(
    first: OwnedOrder, refresh: Callable[[], Awaitable[OwnedOrder]], disconnected: Callable[[], Awaitable[bool]],
    expires_at: int,
) -> AsyncIterator[str]:
    if expires_at <= time.time() or await disconnected():
        return

    previous = first
    yield _order_event(first)
    if first.status in _TERMINAL_STATUSES:
        return

    deadline = asyncio.get_running_loop().time() + min(_STREAM_SECONDS, expires_at - time.time())
    try:
        async with asyncio.timeout_at(deadline):
            while True:
                await asyncio.sleep(_POLL_SECONDS)
                if await disconnected():
                    return
                current = await refresh()
                if current != previous:
                    yield _order_event(current)
                    previous = current
                else:
                    yield ": keep-alive\n\n"
                if current.status in _TERMINAL_STATUSES:
                    return
    except TimeoutError:
        if expires_at <= time.time():
            yield _sse({"type": "error", "status": 401, "message": "Sign in to Twiggy to continue."})
    except CommerceError as exc:
        yield _sse({"type": "error", "status": exc.status, "message": str(exc)})


def _owned_order(data: Any, order_id: UUID) -> OwnedOrder:
    try:
        order = OwnedOrder.model_validate(data)
    except ValidationError as exc:
        raise _invalid_order_response() from exc
    if order.order_id != order_id:
        raise _invalid_order_response()
    return order


def _invalid_order_response() -> CommerceError:
    return CommerceError(502, "INVALID_ORDER_RESPONSE", "Twiggy returned an unexpected order response.")


def _order_event(order: OwnedOrder) -> str:
    return _sse({"type": "order", "order": order.model_dump(mode="json")})


def _sse(data: dict[str, Any]) -> str:
    return f"data: {json.dumps(data, ensure_ascii=False)}\n\n"
