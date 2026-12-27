import json
import time
import unittest
from unittest.mock import AsyncMock, patch
from uuid import uuid4

import httpx
import jwt
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from twiggy_mcp.commerce import Commerce
from twiggy_mcp.config import Settings
from twiggy_mcp.server import create_app


class GroupConversationTest(unittest.TestCase):
    def test_members_share_replies_and_reconnect_after_their_last_message(self):
        key = b"x" * 32
        group = uuid4()
        host, guest, outsider = (str(uuid4()) for _ in range(3))
        path = f"/api/group-orders/{group}/chat"
        room = f"/genie/group-orders/{group}/chat"
        messages = []

        def token(member):
            return jwt.encode({"sub": member, "iss": "twiggy-user", "aud": "twiggy-commerce",
                               "exp": int(time.time()) + 60}, key, algorithm="HS256")

        def gateway(request):
            actor = jwt.decode(request.headers["Authorization"].removeprefix("Bearer "), key,
                               algorithms=["HS256"], audience="twiggy-commerce")["sub"]
            if actor == outsider:
                return httpx.Response(403, json={"code": "MEMBERSHIP_REQUIRED"})
            if request.url.path == path and request.method == "GET":
                after = int(request.url.params.get("after", 0))
                return httpx.Response(200, json=messages[after:])
            if request.url.path == "/api/restaurants/R001/menu":
                return httpx.Response(200, json={"open": True, "dishes": [{"dishId": "D001"}]})
            if request.url.path == "/api/restaurants":
                self.assertEqual(dict(request.url.params), {"city": "Bengaluru", "lat": "12.9", "lng": "77.6"})
                return httpx.Response(200, json=[{"restaurantId": "R001", "matchingDishes": [
                    {"dishId": "D001", "etaMinutes": 18},
                ]}])
            if request.url.path == f"{path}/context":
                self.assertIn("X-Twiggy-Genie-Key", request.headers)
                return httpx.Response(200, json={"restaurantId": "R001", "maxEtaMinutes": 25,
                                                 "deliveryCity": "Bengaluru", "deliveryLat": 12.9, "deliveryLng": 77.6})
            is_reply = request.url.path == f"{path}/1/reply"
            self.assertIn(request.url.path, (path, f"{path}/1/reply"))
            self.assertEqual(is_reply, "X-Twiggy-Genie-Key" in request.headers)
            message = {"id": len(messages) + 1, "kind": "GENIE" if is_reply else "MEMBER",
                       **json.loads(request.content)}
            messages.append(message)
            return httpx.Response(201, json=message)

        commerce = Commerce("http://gateway", transport=httpx.MockTransport(gateway))
        reply = {"text": "@Guest Would you like Idli or Dosa?", "recipientId": guest,
                 "suggestedDishIds": ["D001", "D002"]}
        with patch("twiggy_mcp.group_conversation.waiter_reply", AsyncMock(return_value=reply)) as waiter:
            with TestClient(create_app(Settings(signing_key=key), commerce=commerce)) as client:
                with client.websocket_connect(f"{room}/ws") as denied:
                    denied.send_json({"token": token(outsider)})
                    with self.assertRaises(WebSocketDisconnect) as rejected:
                        denied.receive_json()
                    self.assertEqual(rejected.exception.code, 4403)
                with client.websocket_connect(f"{room}/ws") as first, client.websocket_connect(f"{room}/ws") as second:
                    for socket, member in ((first, host), (second, guest)):
                        socket.send_json({"token": token(member)})
                        self.assertEqual(socket.receive_json(), {"type": "messages", "messages": []})
                    response = client.post(room, headers={"Authorization": f"Bearer {token(host)}"},
                                           json={"text": "@Genie What should we have today?"})
                    self.assertEqual(response.status_code, 201)
                    self.assertEqual(response.json(), messages)
                    for socket in (first, second):
                        received = socket.receive_json()["messages"]
                        if len(received) == 1:
                            received.extend(socket.receive_json()["messages"])
                        self.assertEqual(received, messages)
                with client.websocket_connect(f"{room}/ws") as reconnected:
                    reconnected.send_json({"token": token(guest), "after": 1})
                    self.assertEqual(reconnected.receive_json()["messages"], [messages[1]])
        waiter.assert_awaited_once()
        self.assertEqual(waiter.await_args.args[2]["dishes"], [{"dishId": "D001", "etaMinutes": 18}])
