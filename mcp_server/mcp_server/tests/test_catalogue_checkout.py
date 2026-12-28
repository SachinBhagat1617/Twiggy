import json
import unittest
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch
from uuid import uuid4

import httpx
from langchain_core.messages import AIMessageChunk

from twiggy_mcp.chat import ChatRequest, Genie
from twiggy_mcp.config import Settings


class CatalogueCheckoutTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.dish = {
            "dishId": "D001", "name": "Spicy Paneer Tikka", "vegType": "veg", "jainFriendly": False,
            "spiceLevel": 4, "price": 120, "prepMinutes": 10, "allergenCodes": ["dairy"], "etaMinutes": 24,
        }
        self.cart = {
            "cartId": str(uuid4()), "revision": 0, "restaurantId": None, "restaurantName": None,
            "items": [], "total": 0, "currency": "INR", "etaMinutes": None,
            "constraints": {"budgetCap": None, "maxEtaMinutes": None, "excludeAllergens": []},
            "pricingAvailable": True,
        }
        self.updated = {
            **self.cart, "revision": 1, "restaurantId": "R001", "restaurantName": "Test kitchen", "total": 240,
            "etaMinutes": 24,
            "items": [{"dishId": "D001", "name": self.dish["name"], "quantity": 2, "unitPrice": 120, "total": 240}],
        }
        self.confirmation_id = str(uuid4())
        self.replies = {
            "clarify": "What kind of food would you like today?",
            "no_match": "I couldn't find a match. Would you like a different dish?",
            "over_budget_preview": "Your total is ₹240, above your saved budget of ₹100. Please confirm if you want to proceed.",
            "preview": "Please review the cart and confirm when you're ready.",
            "recommendation": "I found some options that fit your request. Which dish would you like?",
        }
        commerce = Mock(profile=AsyncMock(return_value={
            "city": "Bengaluru", "diet": "veg", "allergens": ["peanut"], "budget": 500,
            "lat": 12.968013, "lng": 77.587095,
        }))
        self.genie = Genie(Settings(signing_key=b"x" * 32, gemini_api_key="test"), commerce,
                           model_factory=lambda: SimpleNamespace(astream=self.gemini_reply))
        self.genie._load_tools = AsyncMock(return_value=[
            SimpleNamespace(name=name) for name in
            ("view_cart", "search_restaurants", "add_to_cart", "preview_order", "place_order")
        ])
        self.calls = []

    async def gemini_reply(self, messages):
        outcome = json.loads(messages[-1].content)["outcome"]
        yield AIMessageChunk(content=self.replies[outcome], usage_metadata={
            "input_tokens": 10, "output_tokens": 8, "total_tokens": 18,
        })

    async def call(self, tool, name, args, call_id):
        self.calls.append((name, args))
        if name == "view_cart":
            return SimpleNamespace(status="success"), self.cart
        if name == "search_restaurants":
            return SimpleNamespace(status="success"), {"restaurants": [{
                "restaurantId": "R001", "restaurantName": "Test kitchen", "city": "Bengaluru", "cuisine": "North Indian",
                "rating": 4.5, "matchingDishes": [self.dish],
            }]}
        if name == "add_to_cart":
            return SimpleNamespace(status="success"), self.updated
        if name == "preview_order":
            return SimpleNamespace(status="success"), {
                "cart": self.updated, "confirmationId": self.confirmation_id, "requiresReconfirmation": False,
                "expiresAt": (datetime.now(UTC) + timedelta(minutes=2)).isoformat(),
                "overBudget": args.get("allow_over_budget", False), "budget": 100,
            }
        self.fail(f"Unexpected tool {name}")

    async def chat(self, message):
        with patch("twiggy_mcp.chat._call_tool", new=AsyncMock(side_effect=self.call)):
            request = ChatRequest(message=message, reportUsage=True)
            return [event async for event in self.genie.stream(request, "test-token", str(uuid4()))]

    async def test_order_uses_per_portion_price_and_keeps_cart_constraints_through_preview(self):
        events = await self.chat("Order 2 spicy paneer tikkas under 300 within 30 minutes, no peanuts")
        self.assertEqual([name for name, _ in self.calls],
                         ["view_cart", "search_restaurants", "add_to_cart", "preview_order"])
        search = self.calls[1][1]
        self.assertEqual((search["max_price"], search["max_eta_minutes"], search["exclude_allergens"]),
                         (150, 30, ["peanut"]))
        self.assertEqual(self.calls[2][1], {
            "dish_id": "D001", "quantity": 2, "budget_cap": 300, "max_eta_minutes": 30,
            "exclude_allergens": ["peanut"],
        })
        preview = next(event["confirmation"] for event in events if event["type"] == "confirmation")
        self.assertEqual(preview["id"], self.confirmation_id)
        self.assertTrue(preview["proof"])
        self.assertEqual(events[-2]["source"], "gemini")
        self.assertEqual(events[-1]["modelCalls"], 1)

    async def test_gemini_cannot_publish_a_false_order_completion(self):
        self.replies["preview"] = "Your order has been placed."
        events = await self.chat("Order 2 spicy paneer tikkas under 300 within 30 minutes, no peanuts")
        self.assertTrue(any(event["type"] == "confirmation" for event in events))
        self.assertFalse(any(event["type"] == "text" for event in events))
        self.assertEqual(events[-2]["type"], "error")
        self.assertIn("Gemini", events[-2]["message"])
        self.assertNotIn("place_order", [name for name, _ in self.calls])

    async def test_gemini_timeout_retries_the_reply_without_replaying_cart_actions(self):
        async def interrupted_reply(messages):
            yield AIMessageChunk(content="Draft reply")
            raise httpx.ReadTimeout("Gemini timed out")

        self.genie.model_factory = Mock(side_effect=[
            SimpleNamespace(astream=interrupted_reply), SimpleNamespace(astream=self.gemini_reply),
        ])
        with patch("twiggy_mcp.chat.asyncio.sleep", new=AsyncMock()):
            events = await self.chat("Order 2 spicy paneer tikkas under 300 within 30 minutes, no peanuts")
        self.assertEqual([name for name, _ in self.calls],
                         ["view_cart", "search_restaurants", "add_to_cart", "preview_order"])
        self.assertEqual([event["text"] for event in events if event["type"] == "text"], [self.replies["preview"]])
        self.assertEqual(events[-1]["modelCalls"], 2)

    async def test_discovery_serializes_limits_without_editing_the_cart(self):
        events = await self.chat("A vegetarian dinner without egg under 150")
        cards = next(event["dishes"] for event in events if event["type"] == "catalogue")
        self.assertEqual(cards[0]["cartLimits"]["budgetCap"], "150")
        json.dumps(events)
        self.assertEqual([name for name, _ in self.calls], ["search_restaurants"])

    async def test_budget_exception_prepares_signed_preview_without_placing(self):
        self.genie.commerce.profile.return_value["budget"] = 100
        events = await self.chat("Order 2 spicy paneer tikkas")
        self.assertEqual([name for name, _ in self.calls], [
            "view_cart", "search_restaurants", "search_restaurants", "add_to_cart", "preview_order",
        ])
        self.assertEqual(self.calls[1][1]["max_price"], 50)
        self.assertTrue(all(args["allow_over_budget"] for _, args in self.calls[2:]))
        quote = next(event["confirmation"] for event in events if event["type"] == "confirmation")
        self.assertEqual((quote["overBudget"], quote["budget"], quote["total"], quote["secondApproval"]),
                         (True, 100, 240, False))
        self.assertTrue(quote["proof"])
        self.assertEqual(events[-2]["text"], self.replies["over_budget_preview"])

    async def test_budget_exception_still_enforces_the_requested_price_cap(self):
        self.genie.commerce.profile.return_value["budget"] = 100
        events = await self.chat("Order 2 spicy paneer tikkas under 200")
        self.assertEqual([name for name, _ in self.calls], ["view_cart", "search_restaurants", "search_restaurants"])
        self.assertEqual(self.calls[2][1]["max_price"], 100)
        self.assertFalse(any(event["type"] == "confirmation" for event in events))

    async def test_no_category_match_explains_result_and_does_not_change_the_cart(self):
        events = await self.chat("A dessert under 150")
        self.assertEqual([name for name, _ in self.calls], ["search_restaurants"])
        outcome = next(event for event in events if event["type"] == "catalogue_outcome")
        self.assertEqual((outcome["status"], outcome["category"], outcome["budget"]), ("no_match", "dessert", 150))
        self.assertIn("different dish", "".join(event["text"] for event in events if event["type"] == "text"))

    async def test_ambiguity_and_existing_cart_require_a_choice(self):
        events = await self.chat("Something nice")
        self.assertFalse(self.calls)
        self.assertIn("What kind of food", events[0]["text"])
        self.cart = self.updated
        events = await self.chat("Order paneer tikka")
        self.assertEqual(self.calls, [("view_cart", {})])
        self.assertIn("already has dishes", next(event["text"] for event in events if event["type"] == "text"))
