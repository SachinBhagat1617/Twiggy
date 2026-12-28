import asyncio
import base64
import hmac
import logging
from collections.abc import Callable
from time import time
from typing import Annotated
from uuid import UUID

import jwt
from fastapi import Depends, FastAPI, Query, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field, SecretStr, StringConstraints, ValidationError

from .auth import user_claims
from .chat import Genie
from .commerce import Commerce, CommerceError
from .group_orders import GROUP_API, NO_STORE
from .group_waiter import group_waiter_candidate, requested_eta_limit, waiter_reply


logger = logging.getLogger(__name__)
ROOM_POLL_SECONDS = 2
ROOM_CONNECTION_SECONDS = 90
Sequence = Annotated[int, Field(ge=0, le=9_007_199_254_740_991)]


class ChatEntry(BaseModel):
    text: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)]


class RoomJoin(BaseModel):
    token: Annotated[SecretStr, Field(min_length=1, max_length=4096)]
    after: Sequence | None = None


async def wait_for_room_activity(wake: asyncio.Event, disconnect: asyncio.Task) -> bool:
    update = asyncio.create_task(wake.wait())
    try:
        await asyncio.wait((update, disconnect), timeout=ROOM_POLL_SECONDS, return_when=asyncio.FIRST_COMPLETED)
        return not disconnect.done()
    finally:
        update.cancel()
        await asyncio.gather(update, return_exceptions=True)


def register_group_conversation(
    app: FastAPI, commerce: Commerce, signed_in: Callable[..., tuple[str, str]], genie: Genie,
) -> None:
    Identity = Annotated[tuple[str, str], Depends(signed_in)]
    genie_key = hmac.digest(genie.settings.signing_key, b"twiggy-group-chat-waiter-v1", "sha256")
    genie_headers = {"X-Twiggy-Genie-Key": base64.b64encode(genie_key).decode("ascii")}
    listeners: dict[UUID, set[asyncio.Event]] = {}

    def wake_room(group_id: UUID) -> None:
        for wake in listeners.get(group_id, ()):
            wake.set()

    async def load_messages(token: str, group_id: UUID, after: int | None = None) -> list:
        params = {"after": after} if after is not None else None
        return await commerce.request(token, "GET", f"{GROUP_API}/{group_id}/chat", params=params)

    async def load_context(token: str, group_id: UUID) -> dict:
        return await commerce.request(token, "GET", f"{GROUP_API}/{group_id}/chat/context",
                                      service_headers=genie_headers)

    async def load_menu(token: str, context: dict, text: str) -> dict:
        restaurant_id = context["restaurantId"]
        menu = await commerce.request(token, "GET", f"/api/restaurants/{restaurant_id}/menu")
        if context.get("maxEtaMinutes") is None and requested_eta_limit(text) is None:
            return menu
        lat, lng = context.get("deliveryLat"), context.get("deliveryLng")
        if not menu["open"] or lat is None or lng is None:
            return menu
        try:
            results = await commerce.request(token, "GET", "/api/restaurants",
                                             params={"city": context["deliveryCity"], "lat": lat, "lng": lng})
        except CommerceError as error:
            logger.info("Group delivery estimate unavailable (%s)", error.code)
            return menu
        matches = next((item["matchingDishes"] for item in results if item["restaurantId"] == restaurant_id), [])
        eta_by_dish = {dish["dishId"]: dish["etaMinutes"] for dish in matches}
        return {**menu, "dishes": [{**dish, "etaMinutes": eta_by_dish.get(dish["dishId"])}
                                   for dish in menu["dishes"]]}

    @app.get("/genie/group-orders/{group_id}/chat")
    async def history(group_id: UUID, identity: Identity,
                      after: Annotated[int | None, Query(ge=0, le=9_007_199_254_740_991)] = None) -> JSONResponse:
        return JSONResponse(await load_messages(identity[0], group_id, after), headers=NO_STORE)

    @app.get("/genie/group-orders/{group_id}/chat/members")
    async def member_names(group_id: UUID, identity: Identity) -> JSONResponse:
        context = await load_context(identity[0], group_id)
        members = [{"userId": member["userId"], "displayName": member["displayName"]}
                   for member in context["members"]]
        return JSONResponse(members, headers=NO_STORE)

    @app.post("/genie/group-orders/{group_id}/chat", status_code=201)
    async def post(group_id: UUID, body: ChatEntry, identity: Identity) -> JSONResponse:
        token, actor_id = identity
        room_path = f"{GROUP_API}/{group_id}/chat"
        message = await commerce.request(token, "POST", room_path, body=body.model_dump())
        wake_room(group_id)
        result = [message]
        if group_waiter_candidate(body.text):
            try:
                context, recent = await asyncio.gather(load_context(token, group_id), load_messages(token, group_id))
                menu = await load_menu(token, context, body.text)
                reply = await waiter_reply(genie, context, menu, body.text, recent, actor_id)
                if reply:
                    saved = await commerce.request(token, "POST", f"{room_path}/{message['id']}/reply",
                                                   body=reply, service_headers=genie_headers)
                    result.append(saved)
                    wake_room(group_id)
            except CommerceError as error:
                logger.warning("Group waiter could not save a reply (%s)", error.code)
            except (ValidationError, KeyError, TypeError) as error:
                logger.warning("Group waiter received an invalid upstream response (%s)", type(error).__name__)
        return JSONResponse(result, status_code=201, headers=NO_STORE)

    @app.websocket("/genie/group-orders/{group_id}/chat/ws")
    async def room_socket(socket: WebSocket, group_id: UUID) -> None:
        await socket.accept()
        try:
            # Browsers cannot send an Authorization header on upgrade. Keep the bearer
            # in the first frame so it never appears in the URL or request logs.
            async with asyncio.timeout(5):
                start = RoomJoin.model_validate_json(await socket.receive_text())
            token = start.token.get_secret_value()
            claims = user_claims(token, genie.settings.signing_key, "twiggy-commerce")
        except WebSocketDisconnect:
            return
        except (TimeoutError, ValidationError, jwt.InvalidTokenError, KeyError, TypeError):
            await socket.close(code=4401)
            return

        wake = asyncio.Event()
        room = listeners.setdefault(group_id, set())
        room.add(wake)
        disconnect = asyncio.create_task(socket.receive())
        cursor = start.after
        first = True
        try:
            deadline = min(time() + ROOM_CONNECTION_SECONDS, claims["exp"])
            while time() < deadline:
                wake.clear()
                messages = await load_messages(token, group_id, cursor)
                if first or messages:
                    await socket.send_json({"type": "messages", "messages": messages})
                    first = False
                if messages:
                    cursor = messages[-1]["id"]
                    if len(messages) == 50:
                        continue
                if not await wait_for_room_activity(wake, disconnect):
                    return
            await socket.close(code=4401 if time() >= claims["exp"] else 1000)
        except (WebSocketDisconnect, OSError):
            pass
        except CommerceError as error:
            code = 4401 if error.status == 401 else 4403 if error.status in {403, 404} else 1013
            await socket.close(code=code)
        finally:
            disconnect.cancel()
            await asyncio.gather(disconnect, return_exceptions=True)
            room.discard(wake)
            if not room:
                listeners.pop(group_id, None)
