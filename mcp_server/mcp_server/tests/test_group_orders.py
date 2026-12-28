import json
import time
import unittest
from uuid import uuid4

import httpx
import jwt

from twiggy_mcp.commerce import Commerce
from twiggy_mcp.config import Settings
from twiggy_mcp.server import create_app
from twiggy_mcp.weather import WeatherClient


class GroupOrdersTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        key = bytes(range(32))
        claims = {"iss": "twiggy-user", "aud": "twiggy-commerce", "sub": str(uuid4()), "exp": int(time.time()) + 60}
        self.headers = {"Authorization": f"Bearer {jwt.encode(claims, key, algorithm='HS256')}"}
        self.first_confirmation = str(uuid4())
        self.second_confirmation = str(uuid4())
        self.expires_at = "2100-01-01T00:00:00Z"
        self.calls = []
        commerce = Commerce("http://mock-gateway", transport=httpx.MockTransport(self.gateway))
        weather = WeatherClient()
        self.addAsyncCleanup(commerce.close)
        self.addAsyncCleanup(weather.close)
        app = create_app(Settings(signing_key=key), commerce=commerce, weather=weather)
        self.client = await self.enterAsyncContext(
            httpx.AsyncClient(base_url="http://genie", transport=httpx.ASGITransport(app=app)),
        )

    def gateway(self, request):
        self.calls.append(request)
        self.assertEqual(request.headers["Authorization"], self.headers["Authorization"])
        if request.url.path == "/api/profile":
            return httpx.Response(200, json={"city": "Bengaluru"})
        if request.url.path == "/api/restaurants":
            self.assertEqual(request.url.params["city"], "Bengaluru")
            return httpx.Response(200, json=[{"restaurantId": "R001"}])
        self.assertEqual(request.url.path, "/api/orders")
        payload = json.loads(request.content)
        if payload == {"confirmationId": self.first_confirmation}:
            return httpx.Response(409, json={
                "code": "RECONFIRM_REQUIRED", "message": "Approve again", "confirmationId": self.second_confirmation,
                "expiresAt": self.expires_at, "paymentInternalReference": "only-for-gateway",
            })
        self.assertEqual(payload, {"confirmationId": self.second_confirmation})
        return httpx.Response(201, json={"orderId": str(uuid4())})

    async def test_uses_the_signed_in_profile_city_and_validates_group_routes(self):
        route = "/genie/group-catalogue/restaurants"
        self.assertEqual((await self.client.get(route)).status_code, 401)
        self.assertEqual((await self.client.get("/genie/group-orders/not-a-group", headers=self.headers)).status_code, 422)
        self.assertEqual((await self.client.get(f"{route}/bad.id/menu", headers=self.headers)).status_code, 422)
        self.assertEqual(self.calls, [])
        result = await self.client.get(route, headers=self.headers)
        self.assertEqual(result.raise_for_status().json(), [{"restaurantId": "R001"}])
        self.assertEqual(result.headers["Cache-Control"], "no-store")

    async def test_forwards_reconfirmation_so_the_browser_can_request_a_second_approval(self):
        route = "/genie/group-orders/checkout"
        first = {"confirmationId": self.first_confirmation}
        self.assertEqual((await self.client.post(route, json=first)).status_code, 401)
        self.assertEqual(self.calls, [])
        result = await self.client.post(route, headers=self.headers, json=first)
        self.assertEqual(result.status_code, 409)
        self.assertEqual(result.headers["Cache-Control"], "no-store")
        self.assertEqual(result.json(), {
            "code": "RECONFIRM_REQUIRED", "message": "Approve again", "confirmationId": self.second_confirmation,
            "expiresAt": self.expires_at,
        })
        self.assertEqual(len(self.calls), 1)
        result = await self.client.post(route, headers=self.headers, json={"confirmationId": self.second_confirmation})
        self.assertEqual(result.status_code, 201)
        self.assertEqual(len(self.calls), 2)
