import json
import time
import unittest
from unittest.mock import AsyncMock, Mock
from uuid import uuid4

import httpx
import jwt
from langchain_core.messages import AIMessageChunk

from twiggy_mcp.chat import ChatRequest, Genie
from twiggy_mcp.chat_profile import profile_change_intent
from twiggy_mcp.commerce import Commerce
from twiggy_mcp.config import Settings
from twiggy_mcp.guardrails import include_in_model_history
from twiggy_mcp.server import create_app
from twiggy_mcp.weather import WeatherClient


class AccountProfileTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.key = bytes(range(32))
        self.sub = str(uuid4())
        self.headers = self.actor_headers(self.sub)
        self.profile = {"addressText": "Test address", "lat": 12.98, "lng": 77.59, "diet": "veg",
                        "profileRevision": 4, "city": "Bengaluru", "budget": 500, "allergens": ["soy"],
                        "email": "private@example.test"}
        self.patches = []
        self.signups = []
        self.upstream_requests = []
        self.model = Mock(side_effect=AssertionError("Account name must come from the authenticated profile"))
        commerce = Commerce("http://mock-gateway", transport=httpx.MockTransport(self.spring))
        weather = WeatherClient()
        self.addAsyncCleanup(commerce.close)
        self.addAsyncCleanup(weather.close)
        app = create_app(Settings(signing_key=self.key), commerce=commerce, weather=weather, model_factory=self.model)
        self.client = await self.enterAsyncContext(
            httpx.AsyncClient(base_url="http://genie", transport=httpx.ASGITransport(app=app)),
        )

    def actor_headers(self, subject):
        token = jwt.encode({
            "iss": "twiggy-user", "aud": "twiggy-commerce", "sub": subject, "exp": int(time.time()) + 60,
        }, self.key, algorithm="HS256")
        return {"Authorization": f"Bearer {token}"}

    def spring(self, request):
        self.upstream_requests.append((request.method, request.url.path))
        if request.url.path == "/api/auth/signup":
            self.signups.append(json.loads(request.content))
            return httpx.Response(201, json={"userId": self.sub})
        if request.url.path == "/api/signup/options":
            self.assertNotIn("Authorization", request.headers)
            return httpx.Response(200, json={"cities": ["Bengaluru", "Pune"], "allergens": ["peanut", "soy", "dairy"]})
        self.assertEqual(request.url.path, "/api/profile")
        self.assertEqual(request.headers["Authorization"], self.headers["Authorization"])
        if request.method == "PATCH":
            payload = json.loads(request.content)
            expected = payload.get("expectedProfileRevision", self.profile["profileRevision"])
            if expected != self.profile["profileRevision"]:
                return httpx.Response(409, json={"code": "PROFILE_CHANGED"})
            self.patches.append(payload)
            if not {"lat", "lng"}.intersection(payload) and any(
                field in payload and payload[field] != self.profile.get(field) for field in ("city", "addressText")
            ):
                self.profile.update(lat=None, lng=None)
            self.profile.update({key: value for key, value in payload.items() if key != "expectedProfileRevision"})
            if "budget" in payload:
                self.profile["budget"] = float(payload["budget"])
            self.profile["profileRevision"] += 1
        return httpx.Response(200, json=self.profile)

    async def test_signup_accepts_optional_name_and_profile_reads_safe_settings(self):
        profile = {"city": "Bengaluru", "diet": "veg", "allergens": [], "budget": 500, "displayName": "Riya"}
        response = await self.client.post("/genie/auth/signup", json={
            "email": "person@example.test", "password": "test-password", "profile": profile,
        })
        self.assertEqual(response.status_code, 201)
        self.assertEqual(self.signups[0]["profile"]["displayName"], "Riya")

        self.assertEqual((await self.client.get("/genie/profile")).status_code, 401)
        result = await self.client.get("/genie/profile", headers=self.headers)
        self.assertEqual(result.headers["Cache-Control"], "no-store")
        self.assertEqual(result.json(), {"displayName": None, "addressText": "Test address", "lat": 12.98, "lng": 77.59,
                                         "city": "Bengaluru", "diet": "veg", "allergens": ["soy"], "budget": 500,
                                         "profileRevision": 4, "preferredSpiceLevel": None, "defaultMaxEtaMinutes": None})

    async def test_profile_updates_keep_omitted_fields_and_can_clear_values(self):
        result = await self.client.patch("/genie/profile", headers=self.headers, json={"displayName": "Riya"})
        self.assertEqual(result.raise_for_status().json(), {
            "displayName": "Riya", "addressText": "Test address", "lat": 12.98, "lng": 77.59,
            "city": "Bengaluru", "diet": "veg", "allergens": ["soy"], "budget": 500, "profileRevision": 5,
            "preferredSpiceLevel": None, "defaultMaxEtaMinutes": None,
        })
        location = {"addressText": "New address", "lat": None, "lng": None}
        result = await self.client.patch("/genie/profile", headers=self.headers, json=location)
        self.assertEqual(result.raise_for_status().json(), {"displayName": "Riya", **location, "city": "Bengaluru",
                         "diet": "veg", "allergens": ["soy"], "budget": 500, "profileRevision": 6,
                         "preferredSpiceLevel": None, "defaultMaxEtaMinutes": None})
        self.assertEqual(self.patches, [{"displayName": "Riya"}, location])
        rejected = await self.client.patch("/genie/profile", headers=self.headers, json={"diet": "invalid"})
        self.assertEqual(rejected.status_code, 422)

    async def test_preferences_forward_changes_and_profile_revision(self):
        changes = {"diet": "jain", "allergens": [], "city": "Pune", "budget": 375.25, "lat": None, "lng": None,
                   "preferredSpiceLevel": 2, "defaultMaxEtaMinutes": 35, "expectedProfileRevision": 4}
        result = await self.client.patch("/genie/profile", headers=self.headers, json=changes)
        self.assertEqual(result.raise_for_status().json(), {"diet": "jain", "allergens": [], "city": "Pune", "budget": 375.25,
                         "lat": None, "lng": None, "addressText": "Test address", "displayName": None, "profileRevision": 5,
                         "preferredSpiceLevel": 2, "defaultMaxEtaMinutes": 35})
        self.assertEqual(self.patches, [changes])

        stale = await self.client.patch("/genie/profile", headers=self.headers, json={"city": "Chennai", "expectedProfileRevision": 4})
        self.assertEqual(stale.status_code, 409)
        invalid = await self.client.patch("/genie/profile", headers=self.headers, json={"allergens": None})
        self.assertEqual(invalid.status_code, 422)
        self.assertEqual(self.patches, [changes])

    async def test_preferences_fields_validate_ranges_and_can_clear_them(self):
        for invalid in ({"preferredSpiceLevel": 6}, {"preferredSpiceLevel": True}, {"defaultMaxEtaMinutes": 0}):
            with self.subTest(invalid=invalid):
                rejected = await self.client.patch("/genie/profile", headers=self.headers, json=invalid)
                self.assertEqual(rejected.status_code, 422)
        self.assertEqual(self.patches, [])
        self.profile.update(preferredSpiceLevel=2, defaultMaxEtaMinutes=35)
        changes = {"preferredSpiceLevel": None, "defaultMaxEtaMinutes": None, "expectedProfileRevision": 4}
        result = await self.client.patch("/genie/profile", headers=self.headers, json=changes)
        self.assertIsNone(result.raise_for_status().json()["defaultMaxEtaMinutes"])
        self.assertIsNone(result.json()["preferredSpiceLevel"])
        self.assertEqual(self.patches, [changes])

    async def test_genie_answers_from_current_signed_in_profile_without_a_model(self):
        message = "whats my name"
        self.assertEqual((await self.client.post("/genie/chat", json={"message": message})).status_code, 401)

        response = await self.client.post("/genie/chat", headers=self.headers, json={"message": message})
        self.assertIn("no display name yet", response.raise_for_status().text)
        await self.client.patch("/genie/profile", headers=self.headers, json={"displayName": "Riya"})

        response = await self.client.post("/genie/chat", headers=self.headers, json={
            "message": message, "history": [{"role": "user", "content": "My name is someone else."}],
        })
        answer = json.loads(response.raise_for_status().text.removeprefix("data: "))["text"]
        self.assertEqual(answer, "Your Twiggy profile name is Riya.")
        self.assertFalse(include_in_model_history(message))
        self.assertFalse(include_in_model_history(answer))
        self.model.assert_not_called()

    async def chat(self, message, *, headers=None, **extra):
        response = await self.client.post("/genie/chat", headers=headers or self.headers, json={"message": message, **extra})
        return [json.loads(line[6:]) for line in response.raise_for_status().text.splitlines() if line.startswith("data: ")]

    async def test_genie_discloses_own_safe_profile_fields(self):
        reply, = await self.chat("show my profile")
        self.assertIn("Vegetarian", reply["text"])
        self.assertIn("soy", reply["text"])
        self.assertNotIn(self.profile["email"], reply["text"])
        self.assertNotIn(self.profile["addressText"], reply["text"])
        self.assertFalse(include_in_model_history(reply["text"]))
        self.model.assert_not_called()

    async def test_typo_in_diet_change_requires_review_and_profile_reads_report_saved_values(self):
        self.profile["allergens"] = ["dairy"]
        preview, prompt = await self.chat("hange my choice to non veg")
        self.assertEqual(preview["type"], "profile_confirmation")
        self.assertIn("Non-vegetarian", preview["confirmation"]["summary"])
        self.assertIn("confirm", prompt["text"].casefold())
        self.assertEqual(self.patches, [])

        saved = (await self.client.get("/genie/profile", headers=self.headers)).raise_for_status().json()
        self.assertEqual(saved["diet"], "veg")
        misleading_history = [{"role": "assistant", "content": "I've updated your profile to non-veg."}]
        reply, = await self.chat("what is my preference", history=misleading_history)
        self.assertIn("Diet: Vegetarian", reply["text"])
        self.assertIn("Allergens to avoid: dairy", reply["text"])
        self.assertIn("options that fit your diet?", reply["text"])

        confirmed = await self.chat("confirm profile update", pendingProfileConfirmation=preview["confirmation"])
        self.assertIn("profile_updated", {event["type"] for event in confirmed})
        self.assertEqual(self.patches, [{"diet": "nonveg", "expectedProfileRevision": 4}])
        saved = (await self.client.get("/genie/profile", headers=self.headers)).raise_for_status().json()
        self.assertEqual((saved["diet"], saved["allergens"]), ("nonveg", ["dairy"]))

        reply, = await self.chat("what is my preference")
        self.assertIn("Diet: Non-vegetarian", reply["text"])
        self.assertIn("Allergens to avoid: dairy", reply["text"])
        self.assertIn("non-vegetarian options?", reply["text"])
        self.model.assert_not_called()

    async def test_combined_profile_edit_reviews_all_changes_and_saves_once(self):
        self.profile.update(allergens=["dairy"], budget=3000)
        previous = dict(self.profile)
        question = "what is my preference"
        reply, = await self.chat(question)
        history = [{"role": "user", "content": question}, {"role": "assistant", "content": reply["text"]}]

        events = await self.chat("change it to non veg and in allergy add peanut and budget decrease to 2k",
                                 history=history)
        pending, = [event["confirmation"] for event in events if event["type"] == "profile_confirmation"]
        self.assertIn("Non-vegetarian", pending["summary"])
        self.assertIn("dairy, peanut", pending["summary"])
        self.assertIn("₹2,000.00", pending["summary"])
        self.assertEqual(self.patches, [])
        self.assertEqual(self.profile, previous)

        approved = await self.chat("confirm profile update", pendingProfileConfirmation=pending)
        self.assertIn("profile_updated", {event["type"] for event in approved})
        patch, = self.patches
        self.assertEqual({**patch, "budget": float(patch["budget"])}, {
            "diet": "nonveg", "allergens": ["dairy", "peanut"], "budget": 2000, "expectedProfileRevision": 4,
        })
        self.assertEqual(self.profile, {**previous, "diet": "nonveg", "allergens": ["dairy", "peanut"],
                                        "budget": 2000, "profileRevision": 5})
        saved, = await self.chat(question)
        self.assertIn("Diet: Non-vegetarian", saved["text"])
        self.assertIn("Allergens to avoid: dairy, peanut", saved["text"])
        self.assertIn("Default budget: ₹2,000.00", saved["text"])
        self.model.assert_not_called()

    async def test_combined_profile_edit_with_unknown_allergen_does_not_preview_partial_changes(self):
        previous = dict(self.profile)
        events = await self.chat("change my diet to non veg and add imaginary nut to my allergens and set my budget to 2k")
        self.assertNotIn("profile_confirmation", {event["type"] for event in events})
        self.assertIn("isn't in Twiggy", " ".join(event.get("text", "") for event in events))
        self.assertEqual(self.patches, [])
        self.assertEqual(self.profile, previous)
        self.model.assert_not_called()

    async def test_allergen_update_is_validated_confirmed_and_stale_on_replay(self):
        unknown = await self.chat("add imaginary nut to my allergens")
        self.assertIn("isn't in Twiggy", unknown[0]["text"])
        self.assertIn("dairy, peanut, soy", unknown[0]["text"])
        preview, prompt = await self.chat("Add peanuts to my allergens")
        self.assertEqual(preview["type"], "profile_confirmation")
        self.assertIn("peanut, soy", preview["confirmation"]["summary"])
        self.assertIn("confirm", prompt["text"])
        self.assertEqual(self.patches, [])

        reply = await self.chat("confirm profile update", pendingProfileConfirmation=preview["confirmation"])
        self.assertEqual([event["type"] for event in reply], ["profile_confirmation", "profile_updated", "text"])
        self.assertEqual(self.patches, [{"allergens": ["peanut", "soy"], "expectedProfileRevision": 4}])
        self.assertEqual(self.profile["diet"], "veg")
        self.assertEqual(self.profile["budget"], 500)

        replay = await self.chat("yes", pendingProfileConfirmation=preview["confirmation"])
        self.assertIn("changed", replay[-1]["text"])
        self.assertEqual(len(self.patches), 1)
        self.model.assert_not_called()

    async def test_natural_allergen_setup_sends_a_confirmable_preview(self):
        question = "Can you set up my allergy?"
        prompt, = await self.chat(question)
        self.assertIn("Which allergens", prompt["text"])
        history = [{"role": "user", "content": question}, {"role": "assistant", "content": prompt["text"]}]
        preview, _ = await self.chat("peanuts", history=history)
        self.assertEqual(preview["type"], "profile_confirmation")
        self.assertIn("peanut, soy", preview["confirmation"]["summary"])
        self.assertEqual(self.patches, [])

        decline = await self.chat("cancel profile update", pendingProfileConfirmation=preview["confirmation"])
        self.assertIsNone(decline[0]["confirmation"])
        self.assertEqual(self.patches, [])
        preview, _ = await self.chat("Add a peanut allergy")
        self.assertEqual(preview["type"], "profile_confirmation")
        await self.chat("yes", pendingProfileConfirmation=preview["confirmation"])
        self.assertEqual(self.patches, [{"allergens": ["peanut", "soy"], "expectedProfileRevision": 4}])
        self.model.assert_not_called()

    async def test_spice_and_eta_defaults_share_the_signed_chat_confirmation(self):
        proposal, _ = await self.chat("Set my spice level to medium and ETA limit to 45 minutes")
        self.assertEqual(proposal["type"], "profile_confirmation")
        pending = proposal["confirmation"]
        self.assertIn("Medium (3/5)", pending["summary"])
        self.assertIn("45 minutes", pending["summary"])
        unconfirmed = await self.chat("confirm profile update")
        self.assertIn("no profile change", unconfirmed[-1]["text"])
        self.assertEqual(self.patches, [])

        approved = await self.chat("confirm profile update", pendingProfileConfirmation=pending)
        self.assertIn({"type": "profile_updated"}, approved)
        self.assertEqual(self.patches, [{"preferredSpiceLevel": 3, "defaultMaxEtaMinutes": 45, "expectedProfileRevision": 4}])
        for message, saved in (("what is my spice level", "Medium (3/5)"), ("what is my ETA limit", "45 minutes")):
            reply, = await self.chat(message)
            self.assertIn(saved, reply["text"])

        to_clear, _ = await self.chat("clear my spice preference and clear my default ETA limit")
        await self.chat("yes", pendingProfileConfirmation=to_clear["confirmation"])
        self.assertEqual(self.patches[-1], {"preferredSpiceLevel": None, "defaultMaxEtaMinutes": None,
                                            "expectedProfileRevision": 5})
        self.model.assert_not_called()

    async def test_chat_asks_for_missing_eta_and_previews_the_followup(self):
        request = "set my ETA limit"
        prompt, = await self.chat(request)
        self.assertIn("What default delivery limit", prompt["text"])
        history = [{"role": "user", "content": request}, {"role": "assistant", "content": prompt["text"]}]
        proposal, _ = await self.chat("30 minutes", history=history)
        self.assertEqual(proposal["type"], "profile_confirmation")
        self.assertIn("30 minutes", proposal["confirmation"]["summary"])
        self.assertEqual(self.patches, [])
        self.model.assert_not_called()

    async def test_profile_decline_wrong_owner_and_checkout_conflict_leave_profile_untouched(self):
        preview, _ = await self.chat("set my diet to Jain")
        pending = preview["confirmation"]
        self.assertIn("Jain", pending["summary"])
        declined = await self.chat("cancel profile update", pendingProfileConfirmation=pending)
        self.assertIn("kept", declined[-1]["text"])
        different_user = await self.chat("yes", headers=self.actor_headers(str(uuid4())), pendingProfileConfirmation=pending)
        self.assertIn("invalid or expired", different_user[-1]["text"])
        forged = await self.chat("yes", pendingProfileConfirmation={**pending, "proof": "fabricated-profile-signature"})
        self.assertIn("invalid or expired", forged[-1]["text"])
        order = {"id": str(uuid4()), "expiresAt": pending["expiresAt"], "proof": "unused-checkout-proof"}
        mixed = await self.chat("yes", pendingConfirmation=order, pendingProfileConfirmation=pending)
        self.assertIn("separate confirmations", mixed[-1]["text"])
        self.assertEqual(self.profile["diet"], "veg")
        self.assertEqual(self.patches, [])

    async def test_chat_profile_edits_keep_original_values_until_the_user_confirms(self):
        cases = (
            ("change the preference to nonveg", {"diet": "nonveg"}, "Non-vegetarian"),
            ("set my default budget to ₹650.25", {"budget": 650.25}, "650.25"),
            ("set my allergens to peanuts and dairy", {"allergens": ["dairy", "peanut"]}, "peanut"),
            ("remove peanuts from my saved allergens", {"allergens": ["dairy"]}, "dairy"),
            ("set my display name to Riya Kapoor", {"displayName": "Riya Kapoor"}, "Riya Kapoor"),
            ("set my delivery address to 12 Lake View Road, Indiranagar",
             {"addressText": "12 Lake View Road, Indiranagar"}, "12 Lake View Road, Indiranagar"),
            ("change my city to Pune", {"city": "Pune"}, "Pune"),
        )
        for message, fields, preview_text in cases:
            with self.subTest(message=message):
                previous = dict(self.profile)
                patch_count = len(self.patches)
                events = await self.chat(message)
                proposal = [event for event in events if event["type"] == "profile_confirmation"]
                self.assertEqual(len(proposal), 1, events)
                pending = proposal[0]["confirmation"]
                self.assertIn(preview_text, pending["summary"])
                self.assertEqual(len(self.patches), patch_count)
                self.assertEqual(self.profile, previous)

                reply = await self.chat("confirm profile update", pendingProfileConfirmation=pending)
                self.assertEqual([event["type"] for event in reply], ["profile_confirmation", "profile_updated", "text"])
                self.assertEqual(len(self.patches), patch_count + 1)
                actual = dict(self.patches[-1])
                if "budget" in actual:
                    actual["budget"] = float(actual["budget"])
                if {"addressText", "city"}.intersection(fields):
                    if {"lat", "lng"}.intersection(actual):
                        self.assertIsNone(actual.pop("lat"))
                        self.assertIsNone(actual.pop("lng"))
                    self.assertEqual((self.profile["lat"], self.profile["lng"]), (None, None))
                self.assertEqual(actual, {**fields, "expectedProfileRevision": previous["profileRevision"]})
                self.assertEqual({field: self.profile[field] for field in fields}, fields)
        self.model.assert_not_called()

    async def test_budget_confirmation_rejects_an_intervening_profile_change(self):
        preview, _ = await self.chat("set my default budget to ₹450.25")
        self.assertIn("₹450.25", preview["confirmation"]["summary"])
        await self.client.patch("/genie/profile", headers=self.headers, json={"displayName": "Riya"})
        stale = await self.chat("yes", pendingProfileConfirmation=preview["confirmation"])
        self.assertIn("changed", stale[-1]["text"])
        self.assertEqual(self.profile["budget"], 500)
        self.assertEqual(self.patches, [{"displayName": "Riya"}])

    async def test_chat_pin_saves_only_after_the_signed_profile_confirmation(self):
        coordinates = "12.955123, 77.710456"
        response = await self.client.post("/genie/chat", json={"message": coordinates})
        self.assertEqual(response.status_code, 401)

        preview, _ = await self.chat(coordinates)
        self.assertEqual(preview["type"], "profile_confirmation")
        pending = preview["confirmation"]
        point = {"lat": 12.955123, "lng": 77.710456}
        self.assertEqual(pending["deliveryPoint"], point)
        self.assertIn("12.955123", pending["summary"])
        self.assertIn("77.710456", pending["summary"])
        self.assertEqual(self.patches, [])
        self.assertEqual((self.profile["lat"], self.profile["lng"]), (12.98, 77.59))

        other_user = await self.chat("confirm profile update", headers=self.actor_headers(str(uuid4())),
                                     pendingProfileConfirmation=pending)
        self.assertIn("invalid or expired", other_user[-1]["text"])
        self.assertEqual(self.patches, [])

        reply = await self.chat("confirm profile update", pendingProfileConfirmation=pending)
        self.assertEqual([event["type"] for event in reply], ["profile_confirmation", "profile_updated", "text"])
        self.assertEqual(self.patches, [{**point, "expectedProfileRevision": 4}])
        self.assertEqual(self.profile["addressText"], "Test address")
        self.assertEqual(self.profile["city"], "Bengaluru")
        self.assertEqual((self.profile["diet"], self.profile["allergens"]), ("veg", ["soy"]))
        self.model.assert_not_called()

    async def test_chat_review_saves_an_address_and_its_pin_together(self):
        preview, _ = await self.chat("change my delivery address to Oak Residences with pin 12.956123, 77.711456")
        self.assertEqual(preview["type"], "profile_confirmation")
        pending = preview["confirmation"]
        point = {"lat": 12.956123, "lng": 77.711456}
        self.assertEqual(pending["deliveryPoint"], point)
        self.assertIn("Oak Residences", pending["summary"])
        self.assertEqual(self.profile["addressText"], "Test address")
        self.assertEqual(self.patches, [])

        reply = await self.chat("confirm profile update", pendingProfileConfirmation=pending)
        self.assertEqual([event["type"] for event in reply], ["profile_confirmation", "profile_updated", "text"])
        self.assertEqual(self.patches, [{"addressText": "Oak Residences", **point, "expectedProfileRevision": 4}])
        self.assertEqual(self.profile["addressText"], "Oak Residences")
        self.assertEqual({field: self.profile[field] for field in point}, point)
        self.model.assert_not_called()

    async def test_explicit_map_links_can_be_reviewed_and_cancelled_without_saving(self):
        for url in (
            "https://www.google.com/maps/search/?api=1&query=12.956123%2C77.711456",
            "https://www.openstreetmap.org/?mlat=12.956123&mlon=77.711456",
        ):
            with self.subTest(url=url):
                preview, _ = await self.chat(url)
                self.assertEqual(preview["type"], "profile_confirmation")
                pending = preview["confirmation"]
                self.assertEqual(pending["deliveryPoint"], {"lat": 12.956123, "lng": 77.711456})
                declined = await self.chat("cancel profile update", pendingProfileConfirmation=pending)
                self.assertEqual(declined[0], {"type": "profile_confirmation", "confirmation": None})
                self.assertEqual(self.patches, [])
        self.assertEqual(self.upstream_requests, [("GET", "/api/profile")] * 2)
        self.model.assert_not_called()

    async def test_short_map_share_link_asks_for_coordinates_without_fetching_it(self):
        reply, = await self.chat("https://maps.app.goo.gl/example")
        self.assertEqual(reply["type"], "text")
        self.assertIn("coordinates", reply["text"].lower())
        self.assertEqual(self.upstream_requests, [])
        self.assertEqual(self.patches, [])
        self.model.assert_not_called()

    async def test_delivery_address_and_pin_messages_stay_out_of_later_model_context(self):
        seen = []

        class InspectModel:
            def bind_tools(self, tools):
                return self

            async def astream(self, messages):
                seen.extend(message.content for message in messages)
                yield AIMessageChunk(content="I can help find a vegetarian dinner.")

        commerce = Mock(profile=AsyncMock(return_value=self.profile))
        genie = Genie(Settings(signing_key=self.key), commerce, model_factory=InspectModel)
        genie.memory.context = AsyncMock(return_value={})
        genie._load_tools = AsyncMock(return_value=[])
        question = "Can you recommend a vegetarian dinner?"
        request = ChatRequest(message=question, history=[
            {"role": "user", "content": "12.955123, 77.710456"},
            {"role": "assistant", "content": "12.955123, 77.710456"},
            {"role": "user", "content": "https://www.google.com/maps/search/?api=1&query=12.956123%2C77.711456"},
            {"role": "user", "content": "set my delivery address to 22 Test Lane, Indiranagar"},
        ])
        events = [event async for event in genie.stream(request, "test-token", self.sub)]
        self.assertEqual(events[-1], {"type": "text", "text": "I can help find a vegetarian dinner."})
        self.assertEqual(seen[-1], question)
        for value in ("12.955123", "77.710456", "12.956123", "77.711456", "22 Test Lane"):
            self.assertNotIn(value, "\n".join(seen))


class ProfileIntentTest(unittest.TestCase):
    def test_one_off_food_requests_do_not_propose_permanent_changes(self):
        for message in (
            "I want to order nonveg foods",
            "Vegetarian meals under ₹300 without peanuts",
            "I’m allergic to peanut for this order",
            "I am allergic to peanut, find me some dosa",
            "I like dosa tonight",
            "I like dosa, order a vada",
        ):
            with self.subTest(message=message):
                self.assertIsNone(profile_change_intent(message))
