import unittest
from unittest.mock import AsyncMock, Mock
from uuid import uuid4

import httpx2
from langchain_core.messages import AIMessageChunk
from langchain_core.tools import tool
from langchain_core.tools import ToolException

from twiggy_mcp.chat import ChatRequest, Genie
from twiggy_mcp.commerce import CommerceError
from twiggy_mcp.config import Settings


class CartChatTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.items = [
            {"dishId": "D001", "name": "Rava Upma (Regular)", "quantity": 1, "unitPrice": 228, "total": 228},
            {"dishId": "D002", "name": "Lemon Rice (Regular)", "quantity": 1, "unitPrice": 228, "total": 228},
        ]
        self.calls = []
        self.quantity_error = None
        self.cart_id = str(uuid4())
        self.genie = Genie(Settings(signing_key=b"x" * 32), Mock(),
                           model_factory=Mock(side_effect=AssertionError("Cart commands should not invoke the model")))

        @tool(response_format="content_and_artifact")
        def view_cart():
            """Read the current cart."""
            self.calls.append(("view_cart",))
            return "", {"structured_content": self.cart()}

        @tool(response_format="content_and_artifact")
        def add_to_cart(dish_id: str, action: str, quantity: int = 1):
            """Edit the current cart."""
            if action == "set_quantity":
                self.calls.append(("add_to_cart", action, dish_id, quantity))
                if self.quantity_error:
                    raise ToolException(self.quantity_error)
                self.items = [
                    {**item, "quantity": quantity, "total": quantity * item["unitPrice"]}
                    if item["dishId"] == dish_id else item for item in self.items
                ]
            else:
                self.calls.append(("add_to_cart", action, dish_id))
                self.items = [item for item in self.items if item["dishId"] != dish_id]
            return "", {"structured_content": self.cart()}

        self.genie._load_tools = AsyncMock(return_value=[view_cart, add_to_cart])

    def cart(self):
        return {
            "cartId": self.cart_id, "revision": len(self.calls), "restaurantId": "R001",
            "restaurantName": "Test kitchen", "items": self.items,
            "total": sum(item["total"] for item in self.items), "currency": "INR", "etaMinutes": None,
            "constraints": {"budgetCap": None, "maxEtaMinutes": None, "excludeAllergens": []},
            "pricingAvailable": True,
        }

    async def stream(self, message, history=(), **fields):
        request = ChatRequest(message=message, history=list(history), **fields)
        return [event async for event in self.genie.stream(request, "test-token", str(uuid4()))]

    async def test_cart_question_with_typo_reads_the_cart_and_returns_the_total(self):
        events = await self.stream("is there something in te cart")
        self.assertEqual([event["type"] for event in events], ["tool_call", "tool_result", "cart", "text"])
        self.assertIn("Rava Upma", events[-1]["text"])
        self.assertIn("Lemon Rice", events[-1]["text"])
        self.assertIn("₹456.00", events[-1]["text"])
        self.genie.model_factory.assert_not_called()

    def cart_with_eta_limit(self, limit):
        return {
            **self.cart(), "etaMinutes": 61,
            "constraints": {"budgetCap": 600, "maxEtaMinutes": limit, "excludeAllergens": ["peanut"]},
        }

    async def test_eta_question_reads_current_cart_limits_and_quote(self):
        cart = self.cart_with_eta_limit(45)
        self.genie.commerce.request = AsyncMock(return_value=cart)

        events = await self.stream("what is my cart ETA limit")

        self.genie.commerce.request.assert_awaited_once_with("test-token", "GET", "/api/cart", body=None)
        self.assertIn({"type": "cart", "cart": cart}, events)
        self.assertIn("45-minute delivery time limit", events[-1]["text"])
        self.assertIn("61 minutes", events[-1]["text"])
        self.genie.model_factory.assert_not_called()

    async def test_eta_chat_update_patches_only_eta_and_invalidates_preview(self):
        cart = self.cart_with_eta_limit(75)
        self.genie.commerce.request = AsyncMock(return_value=cart)

        events = await self.stream("set my cart ETA limit to 75 minutes", pendingConfirmation={
            "id": str(uuid4()), "expiresAt": "2030-01-01T00:00:00Z", "proof": "previous-preview",
        })

        self.genie.commerce.request.assert_awaited_once_with(
            "test-token", "PATCH", "/api/cart", body={"maxEtaMinutes": 75},
        )
        self.assertIn({"type": "confirmation", "confirmation": None}, events)
        self.assertIn({"type": "cart", "cart": cart}, events)
        self.assertIn("75 minutes", events[-1]["text"])
        self.genie.model_factory.assert_not_called()

    async def test_eta_clear_works_from_chat_and_the_cart_editor(self):
        cart = self.cart_with_eta_limit(None)
        for message, fields in (
            ("clear my cart ETA limit", {}),
            ("Remove delivery time limit", {"cartControl": {"action": "set_eta_limit", "maxEtaMinutes": None}}),
        ):
            with self.subTest(message=message):
                self.genie.commerce.request = AsyncMock(return_value=cart)

                events = await self.stream(message, **fields)

                self.genie.commerce.request.assert_awaited_once_with(
                    "test-token", "PATCH", "/api/cart", body={"maxEtaMinutes": None},
                )
                self.assertIn({"type": "confirmation", "confirmation": None}, events)
                self.assertIn({"type": "cart", "cart": cart}, events)
                self.assertIn("Removed the delivery time limit", events[-1]["text"])
        self.genie.model_factory.assert_not_called()

    async def test_eta_rejection_explains_what_to_change_without_claiming_success(self):
        self.genie.commerce.request = AsyncMock(side_effect=CommerceError(409, "ETA_EXCEEDED", "Quote conflict"))

        events = await self.stream("set my cart ETA limit to 15 minutes")

        self.assertEqual([event["type"] for event in events], ["tool_call", "tool_result", "error"])
        self.assertIn("15 minutes", events[-1]["message"])
        self.assertIn("Choose a higher limit", events[-1]["message"])
        self.genie.model_factory.assert_not_called()

    async def test_local_turn_reports_zero_usage_only_on_request(self):
        ordinary = await self.stream("Hello")
        evaluated = await self.stream("Hello", reportUsage=True)
        self.assertEqual(evaluated, [
            *ordinary,
            {"type": "usage", "inputTokens": 0, "outputTokens": 0,
             "cachedInputTokens": 0, "complete": True, "modelCalls": 0},
        ])
        self.genie.model_factory.assert_not_called()

    async def test_remove_it_asks_for_the_dish_and_accepts_the_users_reply(self):
        events = await self.stream("remove it")
        self.assertEqual(self.calls, [("view_cart",)])
        answer = events[-1]["text"]
        self.assertIn("Which dish should I remove?", answer)
        self.assertIn("Rava Upma", answer)
        self.assertIn("Lemon Rice", answer)
        updated = await self.stream("the upma", history=[
            {"role": "user", "content": "remove it"}, {"role": "assistant", "content": answer},
        ])
        self.assertEqual(self.calls[-1], ("add_to_cart", "remove", "D001"))
        self.assertIn("Removed Rava Upma", updated[-1]["text"])
        self.assertEqual([item["dishId"] for item in self.items], ["D002"])
        self.genie.model_factory.assert_not_called()

    async def test_short_acknowledgements_keep_removal_pending_until_a_dish_is_named(self):
        history = []
        for message in ("remove it", "tes", "yes", "हाँ"):
            with self.subTest(message=message):
                events = await self.stream(message, history)
                self.assertEqual([event["type"] for event in events], ["tool_call", "tool_result", "cart", "text"])
                answer = events[-1]["text"]
                self.assertIn("Rava Upma", answer)
                self.assertIn("Lemon Rice", answer)
                history.extend([{"role": "user", "content": message}, {"role": "assistant", "content": answer}])

        self.assertEqual(self.calls, [("view_cart",)] * 4)
        self.assertEqual(len(self.items), 2)
        updated = await self.stream("Lemon Rice", history)
        self.assertIn("Removed Lemon Rice", updated[-1]["text"])
        self.assertEqual([item["dishId"] for item in self.items], ["D001"])
        self.genie.model_factory.assert_not_called()

    async def test_quantity_request_asks_for_missing_details_before_editing(self):
        history = []
        for message, expected in (
            ("Update the quantity in my cart", "Which dish and how many portions?"),
            ("Lemon Rice", "How many portions of Lemon Rice"),
        ):
            events = await self.stream(message, history)
            answer = events[-1]["text"]
            self.assertIn(expected, answer)
            history.extend([{"role": "user", "content": message}, {"role": "assistant", "content": answer}])
        self.assertEqual(self.calls, [("view_cart",)] * 2)

        events = await self.stream("two", history)
        self.assertEqual(self.calls[-1], ("add_to_cart", "set_quantity", "D002", 2))
        self.assertEqual([item["quantity"] for item in self.items], [1, 2])
        self.assertIn("Set Lemon Rice", events[-1]["text"])
        self.genie.model_factory.assert_not_called()

    async def test_make_it_two_keeps_the_quantity_while_clarifying_the_dish(self):
        events = await self.stream("make it two")
        answer = events[-1]["text"]
        self.assertIn("Which dish should I set to 2 portions?", answer)
        self.assertEqual(self.calls, [("view_cart",)])
        await self.stream("Lemon Rice", [{"role": "assistant", "content": answer}])
        self.assertEqual(self.calls[-1], ("add_to_cart", "set_quantity", "D002", 2))

    async def test_make_it_two_on_an_empty_cart_asks_which_dish(self):
        self.items.clear()
        async def grounded(messages):
            self.assertIn("2 portions", messages[-1].content)
            yield AIMessageChunk(content="Which dish would you like 2 portions of?")

        self.genie.settings = Settings(signing_key=b"x" * 32, gemini_api_key="test")
        self.genie.model_factory = Mock(return_value=Mock(astream=grounded))
        events = await self.stream("make it two", reportUsage=True)
        self.assertEqual(self.calls, [("view_cart",)])
        self.assertEqual(events[-2]["text"], "Which dish would you like 2 portions of?")
        self.assertEqual(events[-2]["source"], "gemini")
        self.genie.model_factory.assert_called_once()

    async def test_sidebar_quantity_rejection_shows_a_safe_reason_without_retry(self):
        for error, expected in (
            ("BUDGET_EXCEEDED: internal response", "over its budget"),
            ("CART_CHANGED: internal response", "cart changed"),
            ("CART_ITEM_NOT_FOUND: internal response", "no longer in your cart"),
            ("Unknown internal response", "Review the current cart"),
        ):
            with self.subTest(error=error):
                self.calls.clear()
                self.quantity_error = error
                events = await self.stream("Set Rava Upma quantity to 2", cartControl={
                    "action": "set_quantity", "dishId": "D001", "quantity": 2,
                })
                self.assertEqual([event["type"] for event in events], ["tool_call", "tool_result", "error"])
                self.assertIn(expected, events[-1]["message"])
                self.assertNotIn("internal response", events[-1]["message"])
                self.assertEqual(self.calls, [("add_to_cart", "set_quantity", "D001", 2)])
                self.assertEqual(self.items[0]["quantity"], 1)
        self.genie.model_factory.assert_not_called()

    async def test_google_transport_timeout_retries_the_reply_without_replaying_the_cart_tool(self):
        class Model:
            calls = 0

            def bind_tools(self, _):
                return self

            async def astream(self, _):
                self.calls += 1
                if self.calls == 1:
                    yield AIMessageChunk(content="", tool_call_chunks=[
                        {"name": "view_cart", "args": "{}", "id": "cart", "index": 0},
                    ], usage_metadata={
                        "input_tokens": 90, "output_tokens": 9, "total_tokens": 99,
                        "input_token_details": {"cache_read": 10},
                    })
                elif self.calls == 2:
                    raise httpx2.ReadTimeout("Gemini stream interrupted")
                else:
                    yield AIMessageChunk(content="", usage_metadata={
                        "input_tokens": 120, "output_tokens": 3, "total_tokens": 123,
                        "input_token_details": {"cache_read": 20},
                    })
                    yield AIMessageChunk(content="You have two dishes in your cart.", usage_metadata={
                        "input_tokens": -2, "output_tokens": 17, "total_tokens": 15,
                    })

        model = Model()
        self.genie.model_factory = Mock(return_value=model)
        self.genie.commerce.profile = AsyncMock(return_value={})
        self.genie.memory.context = AsyncMock(return_value={})
        events = await self.stream("Tell me the contents of my cart and compare the dishes.", reportUsage=True)
        self.assertEqual(self.calls, [("view_cart",)])
        self.assertEqual(model.calls, 3)
        self.assertEqual(events[-2:], [
            {"type": "text", "text": "You have two dishes in your cart.", "source": "gemini"},
            {"type": "usage", "inputTokens": 208, "outputTokens": 29,
             "cachedInputTokens": 30, "complete": False, "modelCalls": 3},
        ])

    async def test_successful_model_reply_requires_reported_tokens_for_complete_usage(self):
        class Model:
            def __init__(self, usage):
                self.usage = usage

            def bind_tools(self, _):
                return self

            async def astream(self, _):
                yield AIMessageChunk(content="Vada might be a good choice.", usage_metadata=self.usage)

        self.genie.commerce.profile = AsyncMock(return_value={})
        self.genie.memory.context = AsyncMock(return_value={})
        observed = {"input_tokens": 21, "output_tokens": 6, "total_tokens": 27, "input_token_details": {"cache_read": 5}}
        for metadata, expected in (
            (None, {"inputTokens": 0, "outputTokens": 0, "cachedInputTokens": 0, "complete": False}),
            (observed, {"inputTokens": 21, "outputTokens": 6, "cachedInputTokens": 5, "complete": True}),
        ):
            with self.subTest(metadata=metadata):
                self.genie.model_factory = Mock(return_value=Model(metadata))
                events = await self.stream("Can you plan a three-course menu for a picnic?", reportUsage=True)
                self.assertEqual(events[-1], {"type": "usage", "modelCalls": 1, **expected})
