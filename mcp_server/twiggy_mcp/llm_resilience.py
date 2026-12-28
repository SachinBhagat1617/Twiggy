import asyncio
import math
from collections import deque
from collections.abc import AsyncIterator, Iterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from time import monotonic

import httpx
import httpx2
from langchain_core.exceptions import ModelError, ModelRateLimitError

from .config import Settings


_RATE_WINDOW_SECONDS = 60
_MAX_RETRY_AFTER_SECONDS = 5
_TRANSIENT_STATUS_CODES = {408, 429, 500, 502, 503, 504}
_TRANSIENT_TRANSPORT_ERRORS = (
    httpx.TimeoutException, httpx.NetworkError, httpx.RemoteProtocolError,
    httpx2.TimeoutException, httpx2.NetworkError, httpx2.RemoteProtocolError,
)
_BUSY = "Genie is handling several requests right now. Try again shortly."
_CIRCUIT_OPEN = "Gemini is temporarily unavailable. Try again shortly."


class GeminiUnavailable(ModelError):
    """A local provider admission limit prevented a call from starting."""


def _status_code(error: BaseException) -> int | None:
    for status in (getattr(getattr(error, "response", None), "status_code", None),
                   getattr(error, "status_code", None), getattr(error, "code", None)):
        if isinstance(status, int) and 100 <= status < 600:
            return status
    return None


def _error_chain(error: BaseException) -> Iterator[BaseException]:
    seen: set[int] = set()
    current: BaseException | None = error
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        yield current
        current = current.__cause__


def is_gemini_transient(error: BaseException) -> bool:
    for current in _error_chain(error):
        if (status := _status_code(current)) is not None:
            return status in _TRANSIENT_STATUS_CODES
    return any(isinstance(current, _TRANSIENT_TRANSPORT_ERRORS)
               or (isinstance(current, ModelError) and current.is_retryable)
               for current in _error_chain(error))


def _throttled(error: BaseException) -> bool:
    return any(_status_code(current) == 429 or isinstance(current, ModelRateLimitError)
               for current in _error_chain(error))


def _retry_after_seconds(error: BaseException) -> float | None:
    for current in _error_chain(error):
        response = getattr(current, "response", None)
        headers = getattr(response, "headers", None)
        if not headers:
            continue
        value = next((value for name, value in headers.items() if name.lower() == "retry-after"), None)
        if not isinstance(value, str):
            continue
        try:
            try:
                delay = float(value)
            except ValueError:
                target = parsedate_to_datetime(value)
                if target.tzinfo is None:
                    target = target.replace(tzinfo=UTC)
                delay = max(0.0, (target - datetime.now(UTC)).total_seconds())
        except (TypeError, ValueError, OverflowError):
            continue
        if math.isfinite(delay) and delay >= 0:
            return delay
    return None


def _retry_info_seconds(error: BaseException) -> float | None:
    for current in _error_chain(error):
        payload = getattr(current, "details", None)
        if not isinstance(payload, dict):
            continue
        provider_error = payload.get("error", payload)
        details = provider_error.get("details") if isinstance(provider_error, dict) else None
        if not isinstance(details, list):
            continue
        for detail in details:
            if not isinstance(detail, dict) or detail.get("@type") != "type.googleapis.com/google.rpc.RetryInfo":
                continue
            value = detail.get("retryDelay")
            if not isinstance(value, str) or not value.endswith("s"):
                continue
            try:
                delay = float(value[:-1])
            except ValueError:
                continue
            if math.isfinite(delay) and delay >= 0:
                return delay
    return None


def retry_delay(error: BaseException, *, attempt: int, allowed: bool) -> float | None:
    """Return a delay for at most one safe retry of a provider invocation."""
    if not allowed or attempt != 0 or not is_gemini_transient(error):
        return None
    wait = _retry_after_seconds(error)
    if wait is None:
        wait = _retry_info_seconds(error)
    if wait is None:
        return None if _throttled(error) else 1.0
    return wait if wait <= _MAX_RETRY_AFTER_SECONDS else None


class GeminiResilience:
    """Share request admission and circuit state across the app's Gemini calls."""

    def __init__(self, settings: Settings):
        self._slots = asyncio.Semaphore(settings.gemini_max_concurrency)
        self._queue_timeout = settings.gemini_queue_timeout_seconds
        self._request_limit = settings.gemini_requests_per_minute
        self._failure_threshold = settings.gemini_circuit_failure_threshold
        self._cooldown = settings.gemini_circuit_cooldown_seconds
        self._starts: deque[float] = deque()
        self._failures = 0
        self._generation = 0
        self._open_until: float | None = None
        self._probe_running = False

    @asynccontextmanager
    async def attempt(self) -> AsyncIterator[None]:
        deadline = monotonic() + self._queue_timeout
        self._check_circuit()
        try:
            async with asyncio.timeout(self._queue_timeout):
                await self._slots.acquire()
        except TimeoutError:
            raise GeminiUnavailable(_BUSY) from None

        try:
            generation, probing = await self._admit(deadline)
            try:
                yield
            except BaseException as error:
                self._finish(generation, probing, error)
                raise
            else:
                self._finish(generation, probing, None)
        finally:
            self._slots.release()

    def _check_circuit(self) -> None:
        if self._open_until is not None and (self._probe_running or monotonic() < self._open_until):
            raise GeminiUnavailable(_CIRCUIT_OPEN)

    async def _admit(self, deadline: float) -> tuple[int, bool]:
        while True:
            self._check_circuit()
            now = monotonic()
            while self._starts and self._starts[0] + _RATE_WINDOW_SECONDS <= now:
                self._starts.popleft()
            if now > deadline:
                raise GeminiUnavailable(_BUSY)
            if len(self._starts) < self._request_limit:
                self._starts.append(now)
                probing = self._open_until is not None
                self._probe_running = probing
                return self._generation, probing
            wait = self._starts[0] + _RATE_WINDOW_SECONDS - now
            if now + wait > deadline:
                raise GeminiUnavailable(_BUSY)
            await asyncio.sleep(wait)

    def _finish(self, generation: int, probing: bool, error: BaseException | None) -> None:
        if generation != self._generation:
            return
        if probing:
            self._probe_running = False
        if error is not None and not isinstance(error, Exception):
            return  # A disconnected client releases capacity without counting as a provider failure.
        if error is not None and is_gemini_transient(error):
            self._failures += 1
            if probing or self._failures >= self._failure_threshold:
                self._generation += 1
                self._open_until = monotonic() + self._cooldown
            return
        if error is None or isinstance(error, ModelError):
            # A non-transient model response confirms the provider is reachable too.
            self._failures = 0
            self._open_until = None
