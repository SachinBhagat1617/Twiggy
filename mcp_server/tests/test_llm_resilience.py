import asyncio
import unittest
from datetime import UTC, datetime, timedelta
from email.utils import format_datetime
from unittest.mock import patch

import httpx
from google.genai.errors import ClientError
from langchain_core.exceptions import ModelAuthenticationError, ModelRateLimitError

from twiggy_mcp.config import Settings
from twiggy_mcp.llm_resilience import GeminiResilience, GeminiUnavailable, is_gemini_transient, retry_delay


def provider_error(status: int, retry_after: str | None = None) -> httpx.HTTPStatusError:
    request = httpx.Request("POST", "https://example.test/generate")
    headers = {"Retry-After": retry_after} if retry_after is not None else {}
    response = httpx.Response(status, headers=headers, request=request)
    return httpx.HTTPStatusError("Provider request failed", request=request, response=response)


class RetryPolicyTest(unittest.TestCase):
    def test_retries_transient_failures_only_once_before_side_effects(self):
        timeout = httpx.ReadTimeout("Provider stalled")
        self.assertEqual(retry_delay(timeout, attempt=0, allowed=True), 1)
        self.assertEqual(retry_delay(provider_error(503), attempt=0, allowed=True), 1)
        self.assertIsNone(retry_delay(timeout, attempt=1, allowed=True))
        self.assertIsNone(retry_delay(timeout, attempt=0, allowed=False))
        self.assertIsNone(retry_delay(ModelAuthenticationError("Invalid credential"), attempt=0, allowed=True))
        self.assertFalse(is_gemini_transient(provider_error(403)))
        self.assertFalse(is_gemini_transient(ValueError("Invalid callback")))

    def test_respects_bounded_retry_after_from_wrapped_rate_limit(self):
        throttle = ModelRateLimitError("Provider throttled")
        throttle.__cause__ = provider_error(429, "3")
        self.assertEqual(retry_delay(throttle, attempt=0, allowed=True), 3)
        throttle.__cause__ = provider_error(429, "30")
        self.assertIsNone(retry_delay(throttle, attempt=0, allowed=True))
        throttle.__cause__ = provider_error(429)
        self.assertIsNone(retry_delay(throttle, attempt=0, allowed=True))

    def test_accepts_http_date_retry_after(self):
        target = datetime.now(UTC) + timedelta(seconds=3)
        error = provider_error(429, format_datetime(target, usegmt=True))
        delay = retry_delay(error, attempt=0, allowed=True)
        self.assertIsNotNone(delay)
        self.assertGreater(delay, 0)
        self.assertLessEqual(delay, 3)

    def test_reads_google_rpc_retry_info_with_header_precedence(self):
        detail = {"@type": "type.googleapis.com/google.rpc.RetryInfo", "retryDelay": "2.5s"}
        payload = {"error": {"code": 429, "status": "RESOURCE_EXHAUSTED", "details": [detail]}}
        throttle = ModelRateLimitError("Provider throttled")
        throttle.__cause__ = ClientError(429, payload, response=httpx.Response(429))
        self.assertEqual(retry_delay(throttle, attempt=0, allowed=True), 2.5)
        throttle.__cause__ = ClientError(429, payload, response=httpx.Response(429, headers={"Retry-After": "4"}))
        self.assertEqual(retry_delay(throttle, attempt=0, allowed=True), 4)
        throttle.__cause__ = ClientError(429, payload, response=httpx.Response(429))
        detail["retryDelay"] = "20s"
        self.assertIsNone(retry_delay(throttle, attempt=0, allowed=True))
        detail["retryDelay"] = "malformed"
        self.assertIsNone(retry_delay(throttle, attempt=0, allowed=True))


class GeminiResilienceTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.clock = self.enterContext(patch("twiggy_mcp.llm_resilience.monotonic", return_value=100.0))

    def guard(self, **kwargs) -> GeminiResilience:
        return GeminiResilience(Settings(signing_key=b"x" * 32, **kwargs))

    async def test_rate_limit_counts_admissions_and_replenishes_after_a_minute(self):
        guard = self.guard(gemini_requests_per_minute=2)

        with self.assertRaises(httpx.ReadTimeout):
            async with guard.attempt():
                raise httpx.ReadTimeout("Provider stalled")
        async with guard.attempt():
            pass
        with self.assertRaises(GeminiUnavailable):
            async with guard.attempt():
                self.fail("Rate-limited request reached the provider")
        self.clock.return_value += 60
        async with guard.attempt():
            pass

    async def test_concurrency_backpressure_releases_slot_on_client_cancellation(self):
        guard = self.guard(gemini_max_concurrency=1, gemini_queue_timeout_seconds=0.02,
                           gemini_circuit_failure_threshold=1)
        entered = asyncio.Event()

        async def block_provider():
            async with guard.attempt():
                entered.set()
                await asyncio.Event().wait()

        active = asyncio.create_task(block_provider())
        await entered.wait()
        with self.assertRaises(GeminiUnavailable):
            async with guard.attempt():
                self.fail("A second request entered the only active slot")
        active.cancel()
        with self.assertRaises(asyncio.CancelledError):
            await active
        async with guard.attempt():
            pass

    async def test_circuit_allows_one_probe_after_cooldown_and_recovers(self):
        guard = self.guard(gemini_circuit_failure_threshold=2, gemini_circuit_cooldown_seconds=10)
        for _ in range(2):
            with self.assertRaises(httpx.HTTPStatusError):
                async with guard.attempt():
                    raise provider_error(503)
        with self.assertRaisesRegex(GeminiUnavailable, "temporarily unavailable"):
            async with guard.attempt():
                self.fail("An open circuit admitted a request")

        self.clock.return_value += 10
        started = asyncio.Event()
        release = asyncio.Event()

        async def probe():
            async with guard.attempt():
                started.set()
                await release.wait()

        pending = asyncio.create_task(probe())
        await started.wait()
        with self.assertRaisesRegex(GeminiUnavailable, "temporarily unavailable"):
            async with guard.attempt():
                self.fail("A second probe reached the provider")
        release.set()
        await pending
        async with guard.attempt():
            pass

    async def test_permanent_errors_do_not_open_the_circuit(self):
        guard = self.guard(gemini_circuit_failure_threshold=1)
        with self.assertRaises(ModelAuthenticationError):
            async with guard.attempt():
                raise ModelAuthenticationError("Invalid credential")
        async with guard.attempt():
            pass
