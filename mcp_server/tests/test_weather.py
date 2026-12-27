import unittest
from datetime import UTC, datetime
from unittest.mock import patch

import httpx

from twiggy_mcp.weather import WeatherClient


_OBSERVATION_TIME = datetime(2026, 12, 27, 6, 30, tzinfo=UTC)
_CURRENT_WEATHER = {"current": {"time": int(_OBSERVATION_TIME.timestamp()), "temperature_2m": 24.4, "weather_code": 63}}


class WeatherClientTest(unittest.IsolatedAsyncioTestCase):
    def weather_client(self, handler):
        client = WeatherClient(transport=httpx.MockTransport(handler))
        self.addAsyncCleanup(client.close)
        return client

    async def test_rounds_coordinates_and_reuses_current_conditions_for_nearby_location(self):
        requests = []

        def weather(request):
            requests.append(request)
            return httpx.Response(200, json=_CURRENT_WEATHER)

        client = self.weather_client(weather)
        conditions = await client.current("Bengaluru", 12.99124, 77.59881)
        nearby = await client.current("Bengaluru", 13.00534, 77.61361)

        self.assertEqual(conditions, nearby)
        self.assertEqual(conditions.temperature_c, 24.4)
        self.assertEqual(conditions.condition, "Rain")
        self.assertEqual(conditions.observed_at, _OBSERVATION_TIME)
        self.assertEqual(conditions.weather_code, 63)
        request, = requests
        self.assertEqual(request.url.path, "/v1/forecast")
        self.assertEqual(dict(request.url.params), {
            "latitude": "13.0",
            "longitude": "77.6",
            "current": "temperature_2m,weather_code",
            "temperature_unit": "celsius",
            "timeformat": "unixtime",
        })
        self.assertNotIn("Authorization", request.headers)

    async def test_uses_city_centre_and_skips_unknown_locations_without_coordinates(self):
        requests = []

        def weather(request):
            requests.append(request)
            return httpx.Response(200, json=_CURRENT_WEATHER)

        client = self.weather_client(weather)
        self.assertIsNotNone(await client.current(" Mumbai ", None, None))
        self.assertIsNone(await client.current("Unknown city", None, None))
        request, = requests
        self.assertEqual(request.url.params["latitude"], "19.1")
        self.assertEqual(request.url.params["longitude"], "72.9")

    async def test_refreshes_weather_when_cached_data_expires(self):
        calls = 0

        def weather(_request):
            nonlocal calls
            calls += 1
            return httpx.Response(200, json=_CURRENT_WEATHER)

        client = self.weather_client(weather)
        with patch("twiggy_mcp.weather.monotonic", return_value=0):
            await client.current("Bengaluru", None, None)
        with patch("twiggy_mcp.weather.monotonic", return_value=299):
            await client.current("Bengaluru", None, None)
        self.assertEqual(calls, 1)
        with patch("twiggy_mcp.weather.monotonic", return_value=301):
            await client.current("Bengaluru", None, None)
        self.assertEqual(calls, 2)

    async def test_provider_failures_return_no_weather(self):
        for response in (httpx.Response(429), httpx.Response(200, json={"current": {}}),
                         httpx.Response(200, text="Not JSON")):
            with self.subTest(status=response.status_code, body=response.content):
                client = self.weather_client(lambda _request: response)
                self.assertIsNone(await client.current("Delhi", None, None))

        def timeout(request):
            raise httpx.ReadTimeout("provider did not reply", request=request)

        client = self.weather_client(timeout)
        self.assertIsNone(await client.current("Delhi", None, None))
