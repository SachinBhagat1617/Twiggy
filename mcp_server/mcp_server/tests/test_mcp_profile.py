import json
import unittest
from contextlib import asynccontextmanager
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import httpx
import jwt
from fastmcp import FastMCP
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client

from twiggy_mcp.auth import TwiggyVerifier, user_claims
from twiggy_mcp.chat_profile import ChatProfile
from twiggy_mcp.commerce import Commerce
from twiggy_mcp.memory import PreferenceMemory
from twiggy_mcp.tools import register_tools
from twiggy_mcp.weather import WeatherClient


PROFILE_TOOLS = {"preview_profile_update", "apply_profile_update"}
PERSONAL_TOKEN = "twg_mcp_" + "A" * 43
UPDATED_SETTINGS = {
    "diet": "nonveg", "budget": 600, "allergens": ["dairy"], "display_name": "New Name", "city": "Pune",
    "address_text": "Flat 4, Sample Road", "lat": 18.5204, "lng": 73.8567,
    "preferred_spice_level": 4, "default_max_eta_minutes": 45,
}


class McpProfileTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.key = bytes(range(32))
        self.user_id = str(uuid4())
        self.other_user_id = str(uuid4())
        self.writes = []
        self.saved_summary = None
        self.profile = {"diet": "veg", "budget": 500, "allergens": ["peanut"], "displayName": "Initial Name",
                        "city": "Bengaluru", "addressText": "Old Road", "lat": None, "lng": None,
                        "profileRevision": 2}

        commerce = Commerce("http://mock-spring", transport=httpx.MockTransport(self.spring))
        weather = WeatherClient()
        self.addAsyncCleanup(commerce.close)
        self.addAsyncCleanup(weather.close)
        mcp = FastMCP("Twiggy Test", auth=TwiggyVerifier(self.key, commerce))
        register_tools(mcp, commerce, weather, ChatProfile(commerce, PreferenceMemory(commerce), self.key))
        self.app = mcp.http_app(path="/mcp", stateless_http=True, json_response=True)

    def bearer(self, user_id, audiences):
        return jwt.encode({"iss": "twiggy-user", "sub": user_id, "aud": audiences,
                           "exp": datetime.now(UTC) + timedelta(minutes=5)}, self.key, algorithm="HS256")

    def spring(self, request):
        path = request.url.path
        token = request.headers.get("Authorization", "").removeprefix("Bearer ")
        if path == "/api/mcp/session":
            self.assertEqual(token, PERSONAL_TOKEN)
            return httpx.Response(200, json={"userId": self.user_id,
                                             "expiresAt": (datetime.now(UTC) + timedelta(minutes=5)).isoformat()})
        if path == "/api/signup/options":
            return httpx.Response(200, json={"cities": ["Bengaluru", "Pune"], "allergens": ["dairy", "peanut"]})
        user_id = self.user_id if token == PERSONAL_TOKEN else user_claims(token, self.key, "twiggy-commerce")["sub"]
        self.assertIn(user_id, (self.user_id, self.other_user_id))
        if path == "/api/profile" and request.method == "GET":
            return httpx.Response(200, json=self.profile)
        if path == "/api/profile" and request.method == "PATCH":
            payload = json.loads(request.content)
            if payload["expectedProfileRevision"] != self.profile["profileRevision"]:
                return httpx.Response(409, json={"code": "PROFILE_REVISION_CONFLICT", "message": "The profile changed."})
            self.writes.append((request.method, path, payload.copy()))
            payload.pop("expectedProfileRevision")
            self.profile.update(payload)
            self.profile["profileRevision"] += 1
            return httpx.Response(200, json=self.profile)
        if path == "/api/chat-summaries" and request.method == "GET":
            return httpx.Response(200, json=[self.saved_summary] if self.saved_summary else [])
        if path.startswith("/api/chat-summaries/") and request.method == "PUT":
            payload = json.loads(request.content)
            self.writes.append((request.method, path, payload))
            timestamp = datetime.now(UTC).isoformat()
            self.saved_summary = {**payload, "conversationId": path.rsplit("/", 1)[1],
                                  "createdAt": timestamp, "updatedAt": timestamp}
            return httpx.Response(200, json=self.saved_summary)
        self.fail(f"Unexpected Commerce call: {request.method} {path}")

    @asynccontextmanager
    async def session(self, token):
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=self.app), trust_env=False,
                                     headers={"Authorization": f"Bearer {token}"}) as client:
            async with streamable_http_client("http://genie/mcp", http_client=client) as (read, write, _):
                async with ClientSession(read, write) as session:
                    await session.initialize()
                    yield session

    async def preview(self, session, changes):
        result = await session.call_tool("preview_profile_update", {"changes": changes})
        self.assertFalse(result.isError, result.content)
        confirmation = result.structuredContent["confirmation"]
        return {"confirmation_id": confirmation["id"], "proof": confirmation["proof"]}

    async def test_evaluator_cannot_discover_or_call_profile_tools(self):
        token = self.bearer(self.user_id, ["twiggy-mcp"])
        async with self.app.lifespan(self.app), self.session(token) as session:
            tools = {tool.name for tool in (await session.list_tools()).tools}
            self.assertFalse(PROFILE_TOOLS & tools)
            self.assertIn("search_restaurants", tools)
            for name, arguments in (
                ("preview_profile_update", {"changes": {"diet": "nonveg"}}),
                ("apply_profile_update", {"confirmation_id": str(uuid4()), "proof": "invalid", "confirmed": True}),
            ):
                self.assertTrue((await session.call_tool(name, arguments)).isError)
        self.assertEqual(self.writes, [])

    async def test_personal_token_can_preview_and_confirm_profile_fields(self):
        async with self.app.lifespan(self.app), self.session(PERSONAL_TOKEN) as session:
            self.assertTrue(PROFILE_TOOLS <= {tool.name for tool in (await session.list_tools()).tools})
            approval = await self.preview(session, UPDATED_SETTINGS)
            self.assertEqual(self.writes, [])
            rejected = await session.call_tool("apply_profile_update", {**approval, "confirmed": False})
            self.assertTrue(rejected.isError)
            self.assertEqual(self.writes, [])

            rejected = await session.call_tool("apply_profile_update", {
                **approval, "proof": f"{approval['proof']}tampered", "confirmed": True,
            })
            self.assertTrue(rejected.isError)
            self.assertEqual(self.writes, [])

            saved = await session.call_tool("apply_profile_update", {**approval, "confirmed": True})
            self.assertFalse(saved.isError, saved.content)
            self.assertTrue(saved.structuredContent["updated"])
            self.assertEqual(len(self.writes), 1)
            self.assertEqual(self.writes[0][2]["expectedProfileRevision"], 2)
            self.assertEqual(self.profile["diet"], "nonveg")
            self.assertEqual(self.profile["allergens"], ["dairy"])
            self.assertEqual(float(self.profile["budget"]), 600.0)
            self.assertEqual(self.profile["displayName"], "New Name")
            self.assertEqual(self.profile["city"], "Pune")
            self.assertEqual(self.profile["addressText"], "Flat 4, Sample Road")
            self.assertAlmostEqual(float(self.profile["lat"]), 18.5204)
            self.assertAlmostEqual(float(self.profile["lng"]), 73.8567)
            self.assertEqual(self.profile["preferredSpiceLevel"], 4)
            self.assertEqual(self.profile["defaultMaxEtaMinutes"], 45)

            replayed = await session.call_tool("apply_profile_update", {**approval, "confirmed": True})
            self.assertTrue(replayed.isError)
            self.assertEqual(len(self.writes), 1)

    async def test_confirmed_food_preference_and_cross_account_proof_refusal(self):
        audiences = ["twiggy-commerce", "twiggy-mcp"]
        token = self.bearer(self.user_id, audiences)
        async with self.app.lifespan(self.app):
            async with self.session(token) as session:
                self.assertTrue(PROFILE_TOOLS <= {tool.name for tool in (await session.list_tools()).tools})
                approval = await self.preview(session, {"food_preference": {"kind": "like", "value": "Paneer"}})
                self.assertEqual(self.writes, [])

            async with self.session(self.bearer(self.other_user_id, audiences)) as session:
                refused = await session.call_tool("apply_profile_update", {**approval, "confirmed": True})
                self.assertTrue(refused.isError)
                self.assertEqual(self.writes, [])

            async with self.session(token) as session:
                saved = await session.call_tool("apply_profile_update", {**approval, "confirmed": True})
                self.assertFalse(saved.isError, saved.content)
        self.assertEqual(len(self.writes), 1)
        self.assertEqual(self.saved_summary["preferenceHints"], [{"kind": "like", "value": "Paneer", "source": "EXPLICIT"}])
