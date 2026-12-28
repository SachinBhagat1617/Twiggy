import asyncio
from collections import OrderedDict
from time import monotonic
from typing import Annotated

import httpx
from pydantic import AwareDatetime, BaseModel, Field, StrictInt, ValidationError

from .models import Profile, WireModel


# Approximate city centres for the cities in the organiser's catalogue.
_CITY_CENTRES = {
    "bengaluru": (13.0, 77.6),
    "mumbai": (19.1, 72.9),
    "delhi": (28.6, 77.2),
    "hyderabad": (17.4, 78.5),
    "pune": (18.5, 73.9),
    "chennai": (13.1, 80.3),
}

# Open-Meteo weather interpretation codes, https://open-meteo.com/en/docs#weather_variable_documentation
_CONDITIONS = {
    0: "Clear",
    1: "Mostly clear",
    2: "Partly cloudy",
    3: "Overcast",
    45: "Fog",
    48: "Freezing fog",
    51: "Drizzle",
    53: "Drizzle",
    55: "Drizzle",
    56: "Freezing drizzle",
    57: "Freezing drizzle",
    61: "Rain",
    63: "Rain",
    65: "Heavy rain",
    66: "Freezing rain",
    67: "Freezing rain",
    71: "Snow",
    73: "Snow",
    75: "Heavy snow",
    77: "Snow grains",
    80: "Rain showers",
    81: "Rain showers",
    82: "Heavy rain showers",
    85: "Snow showers",
    86: "Snow showers",
    95: "Thunderstorm",
    96: "Thunderstorm with hail",
    97: "Heavy thunderstorm",
    99: "Thunderstorm with hail",
}
_CACHE_SECONDS = 300
_CACHE_LOCATIONS = 256
_REQUEST_SECONDS = 3.0


class WeatherConditions(WireModel):
    temperature_c: float
    condition: str
    observed_at: AwareDatetime
    weather_code: int


class LocalWeather(WireModel):
    city: str
    weather: WeatherConditions | None


class _CurrentWeather(BaseModel):
    temperature_2m: Annotated[float, Field(strict=True, ge=-100, le=80, allow_inf_nan=False)]
    weather_code: StrictInt
    time: AwareDatetime


class _ForecastResponse(BaseModel):
    current: _CurrentWeather


class WeatherClient:
    def __init__(self, *, transport: httpx.AsyncBaseTransport | None = None):
        self._client = httpx.AsyncClient(
            base_url="https://api.open-meteo.com",
            headers={"Accept": "application/json"},
            timeout=_REQUEST_SECONDS,
            transport=transport,
        )
        self._cache: OrderedDict[tuple[float, float], tuple[float, WeatherConditions]] = OrderedDict()

    async def close(self) -> None:
        await self._client.aclose()

    async def for_profile(self, profile: Profile) -> LocalWeather:
        conditions = await self.current(profile.city, profile.lat, profile.lng)
        return LocalWeather(city=profile.city, weather=conditions)

    async def current(self, city: str, lat: float | None, lng: float | None) -> WeatherConditions | None:
        location = self._location(city, lat, lng)
        if location is None:
            return None
        cached = self._cache.get(location)
        if cached is not None and cached[0] > monotonic():
            self._cache.move_to_end(location)
            return cached[1]

        weather = await self._fetch(*location)
        if weather is not None:
            self._cache[location] = (monotonic() + _CACHE_SECONDS, weather)
            self._cache.move_to_end(location)
            if len(self._cache) > _CACHE_LOCATIONS:
                self._cache.popitem(last=False)
        return weather

    @staticmethod
    def _location(city: str, lat: float | None, lng: float | None) -> tuple[float, float] | None:
        if lat is not None and lng is not None and -90 <= lat <= 90 and -180 <= lng <= 180:
            # Round before the provider request and cache lookup to keep the location coarse.
            return round(lat, 1), round(lng, 1)
        return _CITY_CENTRES.get(city.strip().casefold())

    async def _fetch(self, lat: float, lng: float) -> WeatherConditions | None:
        try:
            async with asyncio.timeout(_REQUEST_SECONDS):
                response = await self._client.get("/v1/forecast", params={
                    "latitude": lat,
                    "longitude": lng,
                    "current": "temperature_2m,weather_code",
                    "temperature_unit": "celsius",
                    "timeformat": "unixtime",
                })
                response.raise_for_status()
                current = _ForecastResponse.model_validate_json(response.content).current
        except (httpx.HTTPError, TimeoutError, ValidationError):
            return None

        return WeatherConditions(
            temperature_c=current.temperature_2m,
            condition=_CONDITIONS.get(current.weather_code, "Unknown conditions"),
            observed_at=current.time,
            weather_code=current.weather_code,
        )
