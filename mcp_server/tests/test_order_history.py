import json
import time
import unittest
from unittest.mock import patch
from uuid import uuid4

import httpx
import jwt

from twiggy_mcp.commerce import Commerce
from twiggy_mcp.config import Settings
from twiggy_mcp.server import create_app
from twiggy_mcp.weather import WeatherClient


class OrderHistoryTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        key = bytes(range(32))
        claims = {"iss": "twiggy-user", "aud": "twiggy-commerce", "sub": str(uuid4()), "exp": int(time.time()) + 60}
        self.headers = {"Authorization": f"Bearer {jwt.encode(claims, key, algorithm='HS256')}"}
        self.eval_headers = {"Authorization": f"Bearer {jwt.encode({**claims, 'aud': 'twiggy-mcp'}, key, algorithm='HS256')}"}
        self.order_id = str(uuid4())
        self.group_id = str(uuid4())
        self.calls = []
        self.statuses = ["PLACED"]
        self.order_history = None
        self.history_status = 200
        self.cancel_status = 200
        self.demo_status = "PLACED"
        self.demo_enabled = False
        commerce = Commerce("http://mock-gateway", transport=httpx.MockTransport(self.gateway))
        weather = WeatherClient()
        self.addAsyncCleanup(commerce.close)
        self.addAsyncCleanup(weather.close)
        app = create_app(Settings(signing_key=key), commerce=commerce, weather=weather)
        self.client = await self.enterAsyncContext(httpx.AsyncClient(
            base_url="http://genie", transport=httpx.ASGITransport(app=app),
        ))

    def order(self, status):
        return {
            "orderId": self.order_id, "status": status, "restaurantId": "R001", "restaurantName": "Test kitchen",
            "items": [{"dishId": "D001", "name": "Dosa", "quantity": 1, "unitPrice": 180, "total": 180}],
            "total": 180, "currency": "INR", "groupCartId": self.group_id, "placedAt": "2026-12-27T01:00:00Z",
            "cancelledAt": "2026-12-27T01:01:00Z" if status == "CANCELLED" else None,
            "delivery": {"city": "Bengaluru", "etaMinutes": 21, "addressText": "Saved address",
                         "lat": 12.98, "lng": 77.58,
                         "estimatedDeliveryAt": None if status == "CANCELLED" else "2026-12-27T01:21:00Z",
                         "remainingEtaMinutes": {"CANCELLED": None, "DELIVERED": 0}.get(status, 19)},
        }

    def gateway(self, request):
        self.assertEqual(request.headers["Authorization"], self.headers["Authorization"])
        self.calls.append((request.method, request.url.path, dict(request.url.params)))
        if request.url.path == "/api/orders":
            if self.history_status != 200:
                return httpx.Response(self.history_status, json={"code": "ORDERING_UNAVAILABLE"})
            if self.order_history is not None:
                return httpx.Response(200, json=self.order_history)
            return httpx.Response(200, json=[self.order("PLACED"), {
                **self.order("DELIVERED"), "orderId": str(uuid4()), "groupCartId": None,
            }])
        if request.url.path == f"/api/orders/{self.order_id}/cancel" and request.method == "POST":
            if self.cancel_status != 200:
                return httpx.Response(self.cancel_status, json={
                    "code": "ORDER_NOT_CANCELLABLE", "message": "This order is already out for delivery.",
                })
            return httpx.Response(200, json=self.order("CANCELLED"))
        if request.url.path == f"/api/orders/{self.order_id}/demo/advance" and request.method == "POST":
            if not self.demo_enabled:
                return httpx.Response(404, json={"code": "DEMO_DISABLED", "message": "Demo mode is off"})
            if json.loads(request.content) != {"expectedStatus": self.demo_status}:
                return httpx.Response(409, json={"code": "ORDER_STATUS_CHANGED", "message": "Order status has changed"})
            next_status = {"PLACED": "ACCEPTED", "ACCEPTED": "PREPARING",
                           "PREPARING": "OUT_FOR_DELIVERY", "OUT_FOR_DELIVERY": "DELIVERED"}
            self.demo_status = next_status[self.demo_status]
            result = {**self.order(self.demo_status), "demoAdvanceAvailable": self.demo_status != "DELIVERED"}
            return httpx.Response(200, json=result)
        if request.url.path == f"/api/orders/{self.order_id}":
            return httpx.Response(200, json=self.order(self.statuses.pop(0)))
        return httpx.Response(404, json={"code": "ORDER_NOT_FOUND", "message": "No order found for this user"})

    async def chat_events(self, message, **options):
        result = await self.client.post("/genie/chat", headers=self.headers, json={"message": message, **options})
        return [json.loads(line[6:]) for line in result.raise_for_status().text.splitlines() if line.startswith("data: ")]

    async def cancellation_confirmation(self, message="cancel my order", **options):
        events = await self.chat_events(message, **options)
        return next(event["confirmation"] for event in events if event["type"] == "order_cancellation")

    async def test_fresh_chat_tracks_the_latest_active_order_and_shows_its_eta(self):
        active = self.order("OUT_FOR_DELIVERY")
        active["delivery"]["remainingEtaMinutes"] = 4
        self.order_history = [{**self.order("DELIVERED"), "orderId": str(uuid4())}, active]

        events = await self.chat_events("where is my order ?")

        order = next(event["order"] for event in events if event["type"] == "order")
        self.assertEqual(order["orderId"], self.order_id)
        self.assertEqual(order["status"], "OUT_FOR_DELIVERY")
        self.assertEqual(order["delivery"]["remainingEtaMinutes"], 4)
        text = next(event["text"] for event in events if event["type"] == "text")
        self.assertIn("out for delivery", text)
        self.assertIn("4 minutes", text)
        self.assertEqual(self.calls, [("GET", "/api/orders", {"page": "0", "limit": "50"})])

    async def test_tracking_reports_a_delivered_order_and_only_reports_empty_history_when_empty(self):
        self.order_history = [self.order("DELIVERED")]
        delivered = await self.chat_events("mera order kahan hai?")
        self.assertEqual(next(event["order"]["status"] for event in delivered if event["type"] == "order"), "DELIVERED")
        self.assertIn("deliver हो गया है", next(event["text"] for event in delivered if event["type"] == "text"))

        self.order_history = []
        empty = await self.chat_events("track my order")
        self.assertFalse(any(event["type"] == "order" for event in empty))
        self.assertIn("any orders", next(event["text"] for event in empty if event["type"] == "text"))

    async def test_tracking_service_failure_does_not_report_an_empty_order_history(self):
        self.history_status = 503
        events = await self.chat_events("Where's my order?")

        self.assertTrue(any(event["type"] == "error" for event in events))
        self.assertTrue(any(event["type"] == "tool_result" and not event["ok"] for event in events))
        self.assertFalse(any(event["type"] in {"order", "text"} for event in events))

    async def test_history_requires_a_login_token_and_proxies_a_bounded_page(self):
        self.assertEqual((await self.client.get("/genie/orders")).status_code, 401)
        self.assertEqual((await self.client.get("/genie/orders", headers=self.eval_headers)).status_code, 401)
        excessive = await self.client.get("/genie/orders", headers=self.headers, params={"limit": 51})
        self.assertEqual(excessive.status_code, 422)
        self.assertEqual(self.calls, [])

        response = await self.client.get("/genie/orders", headers=self.headers, params={"page": 1, "limit": 2})
        self.assertEqual(response.headers["Cache-Control"], "no-store")
        group, personal = response.raise_for_status().json()
        self.assertEqual(group["groupCartId"], self.group_id)
        self.assertIsNone(personal["groupCartId"])
        self.assertEqual([group["status"], personal["status"]], ["PLACED", "DELIVERED"])
        self.assertEqual(group["delivery"]["addressText"], "Saved address")
        self.assertNotIn("lat", group["delivery"])
        self.assertNotIn("lng", group["delivery"])
        self.assertEqual(self.calls, [("GET", "/api/orders", {"page": "1", "limit": "2"})])

    async def test_status_and_cancel_return_the_current_owned_order(self):
        path = f"/genie/orders/{self.order_id}"
        status = await self.client.get(path, headers=self.headers)
        self.assertEqual(status.raise_for_status().json()["status"], "PLACED")
        cancellation = await self.client.post(f"{path}/cancel", headers=self.headers)
        order = cancellation.raise_for_status().json()
        self.assertEqual(order["status"], "CANCELLED")
        self.assertIsNone(order["delivery"]["remainingEtaMinutes"])
        self.assertEqual((await self.client.post(f"/genie/orders/{uuid4()}/cancel", headers=self.headers)).status_code, 404)

    async def test_typed_cancellation_waits_for_confirmation_and_retains_the_order_total(self):
        self.order_history = [self.order("PREPARING")]
        confirmation = await self.cancellation_confirmation()
        self.assertEqual(confirmation["orderId"], self.order_id)
        self.assertEqual(confirmation["restaurantName"], "Test kitchen")
        self.assertEqual(confirmation["total"], 180)
        self.assertEqual([(dish["name"], dish["quantity"]) for dish in confirmation["dishes"]], [("Dosa", 1)])
        self.assertTrue(confirmation["proof"])
        self.assertTrue(confirmation["expiresAt"])
        self.assertFalse(any(method == "POST" for method, _, _ in self.calls))

        events = await self.chat_events("yes", pendingOrderCancellation={"proof": confirmation["proof"]})

        self.assertIn({"type": "order_cancellation", "confirmation": None}, events)
        cancelled = next(event["order"] for event in events if event["type"] == "order")
        self.assertEqual(cancelled["orderId"], self.order_id)
        self.assertEqual(cancelled["status"], "CANCELLED")
        self.assertEqual(cancelled["total"], 180)
        self.assertEqual(cancelled["items"], self.order("CANCELLED")["items"])
        self.assertEqual([call for call in self.calls if call[0] == "POST"],
                         [("POST", f"/api/orders/{self.order_id}/cancel", {})])

    async def test_cancel_button_can_keep_the_order_or_cancel_after_explicit_approval(self):
        confirmation = await self.cancellation_confirmation("Cancel order", cancelOrderId=self.order_id)
        self.assertEqual(confirmation["orderId"], self.order_id)
        self.assertTrue(any(method == "GET" and path == f"/api/orders/{self.order_id}" for method, path, _ in self.calls))

        events = await self.chat_events("Keep order", pendingOrderCancellation={"proof": confirmation["proof"]},
                                        orderCancellationAction="decline")

        self.assertIn({"type": "order_cancellation", "confirmation": None}, events)
        self.assertFalse(any(method == "POST" for method, _, _ in self.calls))

        self.statuses = ["PREPARING"]
        confirmation = await self.cancellation_confirmation("Cancel order", cancelOrderId=self.order_id)
        events = await self.chat_events("Confirm cancellation", pendingOrderCancellation={"proof": confirmation["proof"]},
                                        orderCancellationAction="approve")
        self.assertEqual(next(event["order"]["status"] for event in events if event["type"] == "order"), "CANCELLED")
        self.assertEqual([call for call in self.calls if call[0] == "POST"],
                         [("POST", f"/api/orders/{self.order_id}/cancel", {})])

    async def test_hinglish_cancellation_reaches_confirmation_without_gemini(self):
        for message in ("mera order cancel karo", "मेरा ऑर्डर कैंसल करो"):
            with self.subTest(message=message):
                confirmation = await self.cancellation_confirmation(message, responseLanguage="hi-IN")
                self.assertEqual(confirmation["orderId"], self.order_id)
        self.assertFalse(any(method == "POST" for method, _, _ in self.calls))

    async def test_cancellation_rejects_missing_and_invalid_proofs(self):
        confirmation = await self.cancellation_confirmation()
        proof = confirmation["proof"]
        key = bytes(range(32))
        claims = jwt.decode(proof, options={"verify_signature": False})
        invalid = {
            "expired": jwt.encode({**claims, "exp": int(time.time()) - 1}, key, algorithm="HS256"),
            "foreign": jwt.encode({**claims, "sub": str(uuid4())}, key, algorithm="HS256"),
            "wrong audience": jwt.encode({**claims, "aud": "genie-checkout"}, key, algorithm="HS256"),
            "tampered": proof.rsplit(".", 1)[0] + ".not-a-signature",
        }

        await self.chat_events("Confirm cancellation", orderCancellationAction="approve")
        for kind, invalid_proof in invalid.items():
            with self.subTest(kind=kind):
                events = await self.chat_events("Confirm cancellation", orderCancellationAction="approve",
                                                pendingOrderCancellation={"proof": invalid_proof})
                self.assertFalse(any(event.get("order", {}).get("status") == "CANCELLED" for event in events))
        self.assertFalse(any(method == "POST" for method, _, _ in self.calls))

    async def test_generic_cancellation_does_not_choose_between_multiple_active_orders(self):
        self.order_history = [self.order("PREPARING"), {**self.order("ACCEPTED"), "orderId": str(uuid4())}]

        events = await self.chat_events("cancel my order")

        self.assertFalse(any(event["type"] == "order_cancellation" and event.get("confirmation") for event in events))
        self.assertTrue(any(event["type"] == "text" for event in events))
        self.assertFalse(any(method == "POST" for method, _, _ in self.calls))

    async def test_an_order_out_for_delivery_cannot_receive_a_cancellation_confirmation(self):
        self.statuses = ["OUT_FOR_DELIVERY"]

        events = await self.chat_events("Cancel order", cancelOrderId=self.order_id)

        self.assertFalse(any(event["type"] == "order_cancellation" and event.get("confirmation") for event in events))
        self.assertFalse(any(method == "POST" for method, _, _ in self.calls))

    async def test_confirmation_does_not_report_success_if_order_has_since_left(self):
        confirmation = await self.cancellation_confirmation()
        self.cancel_status = 409
        self.statuses = ["OUT_FOR_DELIVERY"]

        events = await self.chat_events("yes", pendingOrderCancellation={"proof": confirmation["proof"]})

        self.assertTrue(any(event["type"] == "error" and "out for delivery" in event["message"] for event in events))
        self.assertFalse(any(event.get("order", {}).get("status") == "CANCELLED" for event in events))
        self.assertEqual([call for call in self.calls if call[0] == "POST"],
                         [("POST", f"/api/orders/{self.order_id}/cancel", {})])

    async def test_demo_advance_is_authenticated_and_forwards_one_expected_stage(self):
        path = f"/genie/orders/{self.order_id}/demo/advance"
        placed = {"expectedStatus": "PLACED"}
        self.assertEqual((await self.client.post(path, json=placed)).status_code, 401)
        self.assertEqual((await self.client.post(path, json=placed, headers=self.eval_headers)).status_code, 401)
        self.assertEqual((await self.client.post(path, json={"expectedStatus": "DELIVERED"},
                                                 headers=self.headers)).status_code, 422)
        self.assertEqual(self.calls, [])

        unavailable = await self.client.post(path, json=placed, headers=self.headers)
        self.assertEqual(unavailable.status_code, 404)
        self.demo_enabled = True

        for previous, next_status in (("PLACED", "ACCEPTED"), ("ACCEPTED", "PREPARING"),
                                      ("PREPARING", "OUT_FOR_DELIVERY"), ("OUT_FOR_DELIVERY", "DELIVERED")):
            updated = await self.client.post(path, headers=self.headers, json={"expectedStatus": previous})
            self.assertEqual(updated.headers["Cache-Control"], "no-store")
            order = updated.raise_for_status().json()
            self.assertEqual(order["status"], next_status)
            self.assertEqual(order["demoAdvanceAvailable"], next_status != "DELIVERED")
            duplicate = await self.client.post(path, headers=self.headers, json={"expectedStatus": previous})
            self.assertEqual(duplicate.status_code, 409)
            self.assertEqual(self.demo_status, next_status)

    async def test_tracking_stream_requires_ownership_and_closes_on_a_terminal_status(self):
        self.assertEqual((await self.client.get(f"/genie/orders/{self.order_id}/events")).status_code, 401)
        unknown = await self.client.get(f"/genie/orders/{uuid4()}/events", headers=self.headers)
        self.assertEqual(unknown.status_code, 404)
        self.assertNotIn("text/event-stream", unknown.headers["Content-Type"])

        self.statuses = ["ACCEPTED", "ACCEPTED", "DELIVERED"]
        with patch("twiggy_mcp.order_history._POLL_SECONDS", 0.001):
            response = await self.client.get(f"/genie/orders/{self.order_id}/events", headers=self.headers)
        self.assertEqual(response.headers["Cache-Control"], "no-store")
        self.assertIn("text/event-stream", response.headers["Content-Type"])
        text = response.raise_for_status().text
        updates = [json.loads(line[6:]) for line in text.splitlines() if line.startswith("data: ")]
        self.assertEqual([event["type"] for event in updates], ["order", "order"])
        self.assertEqual([event["order"]["status"] for event in updates], ["ACCEPTED", "DELIVERED"])
        self.assertIn(": keep-alive", text)

    async def test_tracking_has_a_time_limit_and_restarts_from_fresh_status(self):
        path = f"/genie/orders/{self.order_id}/events"
        with patch("twiggy_mcp.order_history._STREAM_SECONDS", 0.001):
            first = await self.client.get(path, headers=self.headers)
        self.assertIn('"status": "PLACED"', first.raise_for_status().text)
        self.assertEqual(len(self.calls), 1)

        self.statuses = ["DELIVERED"]
        reconnected = await self.client.get(path, headers=self.headers)
        self.assertIn('"status": "DELIVERED"', reconnected.raise_for_status().text)
        self.assertEqual(len(self.calls), 2)
