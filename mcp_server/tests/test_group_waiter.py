import json
import unittest
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock

from twiggy_mcp.group_waiter import group_waiter_candidate, waiter_reply
from twiggy_mcp.llm_resilience import GeminiUnavailable


HOST = "187e0225-bf3f-4872-b93d-2bc280763549"
FRIEND = "e68b6d6c-9add-4af7-ba1e-8577f943cba7"


@asynccontextmanager
async def available():
    yield


def dish(dish_id, name, price, *, veg_type="veg", codes=(), eta=None):
    return {"dishId": dish_id, "name": name, "price": price, "vegType": veg_type, "allergenCodes": list(codes),
            "spiceLevel": 2, "prepMinutes": 14, "rating": 4.3, "jainFriendly": veg_type == "veg", "etaMinutes": eta}


class GroupWaiterTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.context = {
            "hostUserId": HOST, "restaurantId": "R001", "total": 100, "budgetCap": 500, "status": "OPEN",
            "members": [
                {"userId": HOST, "displayName": "Arun", "diet": "nonveg", "allergens": ["shellfish"]},
                {"userId": FRIEND, "displayName": "Riya", "diet": "veg", "allergens": ["peanuts", "mustard"]},
            ],
        }
        self.menu = {
            "restaurantId": "R001", "restaurantName": "Corner Cafe", "open": True, "openHours": "08:00-21:00",
            "dishes": [
                dish("D1", "Peanut Chicken", 230, veg_type="nonveg", codes=["peanut"]),
                dish("D2", "Idli", 200),
                dish("D3", "Masala Dosa", 240, codes=["dairy"]),
                dish("D4", "Mustard Salad", 180, codes=["mustard"]),
                dish("D5", "Cashew Rice", 510),
                dish("D6", "Lemon Rice", 160),
            ],
        }
        self.model = Mock()
        self.invoke = AsyncMock(return_value={"action": "suggest", "dish_ids": ["D1", "D3", "fake"]})
        self.model.with_structured_output.return_value = SimpleNamespace(ainvoke=self.invoke)
        self.genie = SimpleNamespace(
            settings=SimpleNamespace(gemini_api_key="test"),
            gemini_resilience=SimpleNamespace(attempt=available),
            model_factory=Mock(return_value=self.model),
        )

    async def reply(self, text, history=None):
        return await waiter_reply(self.genie, self.context, self.menu, text, history or [], HOST)

    async def test_human_conversation_and_peer_questions_are_quiet(self):
        for message in ("I'll join in five minutes", "@Riya what should we eat?", "I liked the chicken yesterday",
                        "And I would like to invite Riya"):
            with self.subTest(message=message):
                self.assertFalse(group_waiter_candidate(message))
                self.assertIsNone(await self.reply(message))
        self.assertIsNone(await self.reply("What should we eat @Riya?"))
        self.genie.model_factory.assert_not_called()

    async def test_known_conflict_tags_member_and_offers_only_an_eligible_alternative(self):
        reply = await self.reply("@Genie can @Riya have Peanut Chicken?")
        self.assertTrue(reply["text"].startswith("@Riya, "))
        self.assertIn("non-vegetarian", reply["text"])
        self.assertIn("contains peanut", reply["text"])
        self.assertNotIn("mustard", reply["text"])
        self.assertEqual(FRIEND, reply["recipientId"])
        self.assertIn(reply["suggestedDishId"], {"D2", "D3", "D6"})
        self.genie.model_factory.assert_not_called()

    async def test_conflict_has_no_confirmation_when_no_alternative_fits(self):
        self.context["budgetCap"] = 200
        reply = await self.reply("@Genie can @Riya have Peanut Chicken?")
        self.assertIn("couldn't find an eligible alternative", reply["text"])
        self.assertNotIn("suggestedDishId", reply)
        self.genie.model_factory.assert_not_called()

    async def test_safe_named_dish_requires_only_targeted_member_choice(self):
        reply = await self.reply("@Genie how about Masala Dosa for @Riya?")
        self.assertEqual(FRIEND, reply["recipientId"])
        self.assertEqual("D3", reply["suggestedDishId"])
        self.assertIn("@Riya, would you like to add Masala Dosa", reply["text"])
        self.genie.model_factory.assert_not_called()

    async def test_single_dish_choice_gets_a_confirmation_after_peer_chat(self):
        self.menu["dishes"].extend([
            dish("D7", "Chole Bhature (Regular)", 272, codes=["gluten"]),
            dish("D8", "Chole Bhature (Combo)", 341, codes=["gluten"]),
        ])
        text = "for me one chole bhature"
        history = [{"kind": "MEMBER", "text": "@Riya tell me what you would like"}]
        self.assertTrue(group_waiter_candidate(text))
        reply = await waiter_reply(self.genie, self.context, self.menu, text, history, FRIEND)
        self.assertEqual(FRIEND, reply["recipientId"])
        self.assertEqual("D7", reply["suggestedDishId"])
        self.assertIn("Chole Bhature (Regular)", reply["text"])
        self.assertIn("272.00", reply["text"])
        self.genie.model_factory.assert_not_called()

    async def test_first_person_nonveg_request_targets_sender_in_a_mixed_group(self):
        self.menu["dishes"].append(dish("D7", "Butter Chicken", 272, veg_type="nonveg", codes=["dairy"]))
        self.invoke.return_value = {"action": "suggest", "dish_ids": ["D7"]}
        for question in ("and I would like to have something on non veg suggest me",
                         "@Genie I would like to have something on non veg suggest me"):
            with self.subTest(question=question):
                self.assertTrue(group_waiter_candidate(question))
                reply = await self.reply(question)
                self.assertEqual(HOST, reply["recipientId"])
                self.assertEqual(["D7", "D1"], reply["suggestedDishIds"])
                self.assertIn("Butter Chicken", reply["text"])
                self.assertIn("contains dairy", reply["text"])

    async def test_open_ended_suggestions_prefer_different_eligible_dishes(self):
        self.menu["dishes"].extend([
            dish("D7", "Butter Chicken (Special)", 272, veg_type="nonveg", codes=["dairy"]),
            dish("D8", "Butter Chicken (Combo)", 310, veg_type="nonveg", codes=["dairy"]),
            dish("D9", "Rogan Josh", 272, veg_type="nonveg"),
            dish("D10", "Prawn Curry", 270, veg_type="nonveg", codes=["shellfish"]),
        ])
        self.invoke.return_value = {"action": "suggest", "dish_ids": ["D7"]}
        reply = await self.reply("@Genie I would like to have something on non veg suggest me")
        self.assertEqual(HOST, reply["recipientId"])
        self.assertEqual(["D7", "D1", "D9"], reply["suggestedDishIds"])
        self.assertIn("Rogan Josh", reply["text"])
        self.assertIn("contains dairy", reply["text"])
        self.assertNotIn("Prawn Curry", reply["text"])
        self.assertNotIn("suggestedDishId", reply)
        self.invoke.assert_awaited_once()

    async def test_explicit_request_for_one_suggestion_stays_a_single_confirmation(self):
        self.menu["dishes"].append(dish("D7", "Butter Chicken", 272, veg_type="nonveg", codes=["dairy"]))
        self.invoke.return_value = {"action": "suggest", "dish_ids": ["D7", "D1"]}
        reply = await self.reply("@Genie give me just one non veg suggestion for me")
        self.assertEqual("D7", reply["suggestedDishId"])
        self.assertNotIn("suggestedDishIds", reply)

    async def test_member_diet_is_checked_for_the_requesting_member(self):
        query = "@Genie I would like something non veg"
        reply = await waiter_reply(self.genie, self.context, self.menu, query, [], FRIEND)
        self.assertIn("Your saved diet excludes non-vegetarian dishes", reply["text"])
        self.assertNotEqual("D1", reply.get("suggestedDishId"))
        self.genie.model_factory.assert_not_called()

    async def test_vegetarian_host_does_not_block_nonveg_suggestion_for_guest(self):
        self.context["members"][0]["diet"] = "veg"
        self.context["members"][1]["diet"] = "nonveg"
        self.menu["dishes"].append(dish("D7", "Butter Chicken", 272, veg_type="nonveg", codes=["dairy"]))
        self.invoke.return_value = {"action": "suggest", "dish_ids": ["D7"]}
        reply = await waiter_reply(self.genie, self.context, self.menu, "I would like something non veg", [], FRIEND)
        self.assertEqual(FRIEND, reply["recipientId"])
        self.assertEqual("D7", reply["suggestedDishId"])

        shared = await self.reply("@Genie suggest non veg dishes we can share")
        self.assertIn("won't suit everyone", shared["text"])
        self.assertNotIn("suggestedDishId", shared)
        self.invoke.assert_awaited_once()

    async def test_host_allergens_still_apply_to_a_guest_suggestion(self):
        self.context["members"][0]["allergens"] = ["dairy"]
        self.context["members"][1]["diet"] = "nonveg"
        self.menu["dishes"].append(dish("D7", "Butter Chicken", 272, veg_type="nonveg", codes=["dairy"]))
        reply = await waiter_reply(self.genie, self.context, self.menu, "Can I have Butter Chicken?", [], FRIEND)
        self.assertIn("contains dairy", reply["text"])
        self.assertIn("conflicts", reply["text"])
        self.assertNotEqual("D7", reply.get("suggestedDishId"))
        self.genie.model_factory.assert_not_called()

    async def test_same_menu_dish_may_exceed_remaining_group_budget(self):
        self.context["budgetCap"] = 300
        reply = await self.reply("I would like something non veg")
        self.assertIn("remaining ₹200.00 budget", reply["text"])
        self.assertNotIn("suggestedDishId", reply)
        self.genie.model_factory.assert_not_called()

    async def test_semantic_request_sends_only_eligible_menu_and_uses_verified_ids(self):
        for question in ("kuch halka", "kya khaye", "we feel like having something light", "tell me what we should eat"):
            self.assertTrue(group_waiter_candidate(question))
        reply = await self.reply("Can we split something?", [
            {"kind": "MEMBER", "text": "I'm hungry", "senderName": "Riya"},
            {"kind": "GENIE", "text": "private metadata", "senderName": "Genie"},
        ])
        self.assertIn("Masala Dosa", reply["text"])
        self.assertNotIn("Peanut Chicken", reply["text"])
        self.assertNotIn("fake", reply["text"])
        self.assertNotIn("recipientId", reply)
        self.invoke.assert_awaited_once()
        model_message = self.invoke.await_args.args[0][1].content
        payload = json.loads(model_message)
        self.assertEqual({"D2", "D3", "D6"}, {item["id"] for item in payload["eligibleMenu"]})
        self.assertEqual(["I'm hungry"], payload["recentGroupMessages"])
        for private in ("Riya", "Arun", "shellfish", "mustard", HOST, FRIEND, "private metadata"):
            self.assertNotIn(private, model_message)

    async def test_fallback_answers_normal_food_request_when_circuit_is_open(self):
        @asynccontextmanager
        async def busy():
            raise GeminiUnavailable("temporarily unavailable")
            yield

        self.genie.gemini_resilience.attempt = busy
        reply = await self.reply("What should we have today?")
        self.assertIn("Lemon Rice", reply["text"])
        self.assertNotIn("Peanut Chicken", reply["text"])
        self.invoke.assert_not_awaited()

    async def test_options_honor_inline_diet_allergens_and_price(self):
        self.context["members"][1]["diet"] = "nonveg"
        self.genie.settings.gemini_api_key = None
        reply = await self.reply("@Genie suggest vegetarian dishes without dairy under ₹210.")
        self.assertIn("Idli", reply["text"])
        self.assertIn("Lemon Rice", reply["text"])
        self.assertNotIn("Peanut Chicken", reply["text"])
        self.assertNotIn("Masala Dosa", reply["text"])
        self.genie.model_factory.assert_not_called()

    async def test_menu_without_eta_cannot_promise_delivery_limit(self):
        self.context["maxEtaMinutes"] = 30
        reply = await self.reply("@Genie suggest Masala Dosa for @Riya")
        self.assertIn("can't verify the 30-minute delivery limit", reply["text"])
        self.assertNotIn("suggestedDishId", reply)
        self.genie.model_factory.assert_not_called()

    async def test_delivery_limit_does_not_become_a_price_cap(self):
        self.menu["dishes"][2]["etaMinutes"] = 21
        reply = await self.reply("@Genie can we have Masala Dosa for @Riya within 30 minutes?")
        self.assertEqual("D3", reply["suggestedDishId"])
