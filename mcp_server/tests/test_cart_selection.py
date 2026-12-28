import copy
import unittest
from unittest.mock import AsyncMock, Mock
from uuid import uuid4

from langchain_core.tools import tool

from twiggy_mcp.chat import ChatRequest, Genie
from twiggy_mcp.commerce import CommerceError
from twiggy_mcp.config import Settings


DISHES = {"D001": "Masala Dosa", "D002": "Rava Upma", "D003": "Idli Sambar"}


class CartSelectionTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.calls = []
        self.reject = None
        self.subject = str(uuid4())
        self.cart = {
            "cartId": str(uuid4()), "revision": 0, "restaurantId": None, "restaurantName": None,
            "items": [], "total": 0, "currency": "INR", "etaMinutes": None, "pricingAvailable": True,
            "constraints": {"budgetCap": 250, "maxEtaMinutes": 21, "excludeAllergens": []},
        }

        @tool(response_format="content_and_artifact")
        def get_menu(restaurant_id: str):
            """Read the selected restaurant menu."""
            self.calls.append(("menu", restaurant_id))
            dishes = [
                {"dishId": dish_id, "name": name, "vegType": "veg", "jainFriendly": True,
                 "price": 100, "prepMinutes": 10, "spiceLevel": 1, "allergenCodes": []}
                for dish_id, name in DISHES.items()
            ]
            menu = {"restaurantId": "R001", "restaurantName": "Chaat Hub 1", "open": True,
                    "openHours": "08:00-20:00", "dishes": dishes}
            return "", {"structured_content": menu}

        @tool(response_format="content_and_artifact")
        def view_cart():
            """Read the owned cart and its revision."""
            return "", {"structured_content": self.cart}

        self.commerce = Mock(request=AsyncMock(side_effect=self.batch))
        self.model_factory = Mock(side_effect=AssertionError("Selected cards don't need the model"))
        self.genie = Genie(Settings(signing_key=b"x" * 32), self.commerce, model_factory=self.model_factory)
        self.genie._load_tools = AsyncMock(return_value=[get_menu, view_cart])

    def batch(self, token, method, path, *, params, body):
        self.assertEqual((token, method, path), ("test-token", "POST", "/api/cart/items"))
        self.assertEqual(params, {"batch": "true"})
        if body["expectedCartId"] != self.cart["cartId"] or body["expectedRevision"] != self.cart["revision"]:
            raise CommerceError(409, "CART_CHANGED", "The cart changed.")
        if self.reject in body["dishIds"]:
            raise CommerceError(409, "BUDGET_EXCEEDED", "The cart would exceed the budget.")
        previous = self.cart["constraints"]
        proposed = body.get("constraints") or {}
        constraints = {
            "budgetCap": min(previous["budgetCap"], proposed.get("budgetCap", previous["budgetCap"])),
            "maxEtaMinutes": min(previous["maxEtaMinutes"], proposed.get("maxEtaMinutes", previous["maxEtaMinutes"])),
            "excludeAllergens": sorted(set(previous["excludeAllergens"]) | set(proposed.get("excludeAllergens", []))),
        }
        items = [] if body["replace"] else copy.deepcopy(self.cart["items"])
        for dish_id in body["dishIds"]:
            items.append({"dishId": dish_id, "name": DISHES[dish_id], "quantity": 1, "unitPrice": 100, "total": 100})
        self.cart = {
            **self.cart, "restaurantId": body["restaurantId"], "restaurantName": "Chaat Hub 1",
            "revision": self.cart["revision"] + 1, "items": items, "constraints": constraints,
            "total": sum(item["total"] for item in items),
        }
        return self.cart

    async def stream(self, request, *, subject=None):
        events = [event async for event in self.genie.stream(request, "test-token", subject or self.subject)]
        self.model_factory.assert_not_called()
        return events

    def select(self, dish_ids, **options):
        return self.stream(ChatRequest(message="Add the selected dishes", selectedDishes={
            "restaurantId": "R001", "dishIds": dish_ids, **options,
        }))

    @staticmethod
    def shown_history(*, second_dosa=False):
        first = {"dishId": "D001", "name": "Masala Dosa", "restaurantId": "R001", "restaurantName": "Chaat Hub 1",
                 "cartLimits": {"budgetCap": 200, "maxEtaMinutes": 30, "excludeAllergens": ["peanut"]}}
        second = ({"dishId": "D011", "name": "Masala Dosa", "restaurantId": "R002", "restaurantName": "Royal Co 19"}
                  if second_dosa else
                  {"dishId": "D002", "name": "Rava Upma", "restaurantId": "R001", "restaurantName": "Chaat Hub 1"})
        return [{"role": "assistant", "content": "Here are the dishes.", "shownDishes": [first, second]}]

    @staticmethod
    def dish_prompt(events):
        return next(event["confirmation"] for event in events
                    if event["type"] == "dish_add_confirmation" and event["confirmation"])

    def decide(self, proof, action=None, *, subject=None):
        return self.stream(ChatRequest(message="yes" if action is None else action,
                                       pendingCartReplacement={"proof": proof}, cartReplacementAction=action),
                           subject=subject)

    @staticmethod
    def confirmation(events):
        return next(event["confirmation"] for event in events if event["type"] == "cart_replacement")

    def existing_cart(self):
        self.cart.update(revision=7, restaurantId="R002", restaurantName="Royal Co 19", total=228, items=[
            {"dishId": "D0465", "name": "Veg Hakka Noodles", "quantity": 1, "unitPrice": 228, "total": 228},
        ])
        return copy.deepcopy(self.cart)

    async def test_selection_adds_unique_ids_in_one_batch_with_requested_limits(self):
        limits = {"budgetCap": 300, "maxEtaMinutes": 30, "excludeAllergens": ["dairy"]}
        events = await self.select(["D001", "D002", "D002"], limits=limits)
        self.assertEqual(self.calls, [("menu", "R001")])
        self.commerce.request.assert_awaited_once_with("test-token", "POST", "/api/cart/items", params={"batch": "true"}, body={
            "expectedCartId": self.cart["cartId"], "expectedRevision": 0,
            "restaurantId": "R001", "dishIds": ["D001", "D002"], "replace": False, "constraints": limits,
        })
        self.assertEqual(self.cart["constraints"], {"budgetCap": 250, "maxEtaMinutes": 21, "excludeAllergens": ["dairy"]})
        self.assertEqual(sum(event["type"] == "cart" for event in events), 1)
        self.assertFalse(any(event["type"] == "cart_replacement" and event["confirmation"] for event in events))

    async def test_selection_checks_all_ids_against_one_menu_before_any_edit(self):
        events = await self.select(["D001", "OUTSIDE"])
        self.assertEqual(self.calls, [("menu", "R001")])
        self.commerce.request.assert_not_awaited()
        self.assertIn("no longer fit", events[-1]["text"])

    async def test_rejected_batch_leaves_the_cart_unchanged(self):
        self.reject = "D002"
        before = copy.deepcopy(self.cart)
        events = await self.select(["D001", "D002", "D003"])
        self.commerce.request.assert_awaited_once()
        self.assertEqual(self.cart, before)
        self.assertTrue(any(event["type"] == "error" or event["type"] == "text" for event in events))
        self.assertTrue(all(event["cart"] == before for event in events if event["type"] == "cart"))

    async def test_cross_restaurant_preview_requires_approval_and_decline_leaves_cart_alone(self):
        before = self.existing_cart()
        events = await self.select(["D001"])
        pending = self.confirmation(events)
        self.assertEqual((pending["fromRestaurant"], pending["toRestaurant"]), ("Royal Co 19", "Chaat Hub 1"))
        self.assertEqual(pending["dishes"], [{"name": "Masala Dosa", "quantity": 1}])
        self.assertTrue(pending["expiresAt"])
        self.commerce.request.assert_not_awaited()
        self.assertEqual(self.cart, before)

        declined = await self.decide(pending["proof"], "decline")
        self.assertIsNone(self.confirmation(declined))
        self.commerce.request.assert_not_awaited()
        self.assertEqual(self.cart, before)

    async def test_typed_yes_replaces_the_reviewed_cart_revision_and_returns_named_dishes(self):
        before = self.existing_cart()
        pending = self.confirmation(await self.select(["D001", "D002"]))
        approved = await self.decide(pending["proof"])
        self.commerce.request.assert_awaited_once_with("test-token", "POST", "/api/cart/items", params={"batch": "true"}, body={
            "expectedCartId": before["cartId"], "expectedRevision": before["revision"],
            "restaurantId": "R001", "dishIds": ["D001", "D002"], "replace": True,
        })
        updated = next(event["cart"] for event in approved if event["type"] == "cart")
        self.assertEqual([item["name"] for item in updated["items"]], ["Masala Dosa", "Rava Upma"])
        self.assertIn("Masala Dosa", approved[-1]["text"])
        self.assertIsNone(self.confirmation(approved))

    async def test_proof_cannot_be_tampered_or_used_by_another_account(self):
        before = self.existing_cart()
        proof = self.confirmation(await self.select(["D001"]))["proof"]
        head, payload, signature = proof.split(".")
        changed_signature = ("A" if signature[0] != "A" else "B") + signature[1:]
        changed = f"{head}.{payload}.{changed_signature}"
        await self.decide(changed, "approve")
        await self.decide(proof, "approve", subject=str(uuid4()))
        self.commerce.request.assert_not_awaited()
        self.assertEqual(self.cart, before)

    async def test_stale_approval_leaves_newer_cart_intact(self):
        self.existing_cart()
        proof = self.confirmation(await self.select(["D001"]))["proof"]
        self.cart["revision"] = 8
        before = copy.deepcopy(self.cart)
        events = await self.decide(proof, "approve")
        self.assertEqual(self.cart, before)
        self.assertTrue(all(event["cart"] == before for event in events if event["type"] == "cart"))
        self.assertTrue(any("cart changed" in event.get("message", event.get("text", "")).lower() for event in events))

    async def test_typo_confirmation_adds_the_reviewed_dish_only_once(self):
        events = await self.stream(ChatRequest(message="Add masla dosa", history=self.shown_history()))
        self.assertIn("Did you mean Masala Dosa from Chaat Hub 1?", events[-1]["text"])
        pending = self.dish_prompt(events)
        self.commerce.request.assert_not_awaited()

        approval = ChatRequest(message="yes", pendingDishAddConfirmation=pending)
        await self.stream(approval, subject=str(uuid4()))
        self.commerce.request.assert_not_awaited()
        await self.stream(approval)
        self.commerce.request.assert_awaited_once()
        self.assertEqual(self.cart["items"][0]["dishId"], "D001")
        self.assertEqual(self.cart["constraints"]["budgetCap"], 200)

        replay = await self.stream(approval)
        self.commerce.request.assert_awaited_once()
        self.assertIn("Your cart changed", replay[-1]["text"])

    async def test_typo_decline_never_changes_the_cart(self):
        preview = await self.stream(ChatRequest(message="Add masla dosa", history=self.shown_history()))
        events = await self.stream(ChatRequest(message="no", pendingDishAddConfirmation=self.dish_prompt(preview)))
        self.commerce.request.assert_not_awaited()
        self.assertFalse(self.cart["items"])
        self.assertIn("kept your cart", events[-1]["text"])

    async def test_ambiguous_dish_asks_for_a_restaurant_then_uses_replacement_approval(self):
        before = self.existing_cart()
        events = await self.stream(ChatRequest(message="Add Masala Dosa", history=self.shown_history(second_dosa=True)))
        self.assertIn("Chaat Hub 1", events[-1]["text"])
        self.assertIn("Royal Co 19", events[-1]["text"])
        pending = self.dish_prompt(events)
        self.commerce.request.assert_not_awaited()

        events = await self.stream(ChatRequest(message="Add option 1", pendingDishAddConfirmation=pending))
        replacement = self.confirmation(events)
        self.assertEqual(replacement["toRestaurant"], "Chaat Hub 1")
        self.assertEqual(self.cart, before)
        self.commerce.request.assert_not_awaited()

        await self.decide(replacement["proof"], "approve")
        self.commerce.request.assert_awaited_once()
        self.assertEqual([item["dishId"] for item in self.cart["items"]], ["D001"])
