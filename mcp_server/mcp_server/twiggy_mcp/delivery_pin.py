import re
import unicodedata
from dataclasses import dataclass
from decimal import Decimal
from urllib.parse import parse_qs, urlsplit

from pydantic import BaseModel, ConfigDict, Field


PIN_HELP = "Paste the map pin’s latitude and longitude here, or a map link that contains them. I’ll show the point before saving it."

_DECIMAL = r"[+-]?(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)"
_NUMBER = re.compile(_DECIMAL)
_COORDINATES = re.compile(rf"({_DECIMAL})(?:\s*,\s*|\s+)({_DECIMAL})")
_PIN_PREFIX = re.compile(
    r"(?:(?:please\s+)?(?:set|save|update|change)\s+(?:my\s+|the\s+)?)?"
    r"(?:delivery (?:pin|point|location)|map pin)\b(?:\s+to\b)?\s*:?\s*(.*)",
    re.IGNORECASE | re.DOTALL,
)
_ADDRESS = re.compile(r"^(?:address|delivery address|deliver to)\b", re.IGNORECASE)
_GOOGLE = {"google.com", "www.google.com", "maps.google.com",
           "google.co.in", "www.google.co.in", "maps.google.co.in"}
_OSM = {"openstreetmap.org", "www.openstreetmap.org"}
_SHORT_MAPS = {"maps.app.goo.gl", "goo.gl"}


class DeliveryPoint(BaseModel):
    model_config = ConfigDict(extra="forbid")

    lat: float = Field(ge=-90, le=90, allow_inf_nan=False)
    lng: float = Field(ge=-180, le=180, allow_inf_nan=False)


@dataclass(frozen=True)
class DeliveryPinRequest:
    point: DeliveryPoint | None
    short_link: bool = False


def delivery_pin_request(message: str) -> DeliveryPinRequest | None:
    text = unicodedata.normalize("NFKC", message).strip()
    command = _PIN_PREFIX.fullmatch(text)
    value = command[1].strip() if command else text
    if match := _COORDINATES.fullmatch(value):
        if command or "," in value or all("." in part for part in match.groups()):
            return DeliveryPinRequest(_point(*match.groups()))

    if value.lower().startswith(("https://", "http://")):
        try:
            url = urlsplit(value)
            host = url.hostname
            if host in _SHORT_MAPS:
                return DeliveryPinRequest(None, short_link=True)
            if host in _GOOGLE | _OSM:
                if url.scheme != "https" or "@" in url.netloc or url.port is not None or re.search(r"\s", value):
                    return DeliveryPinRequest(None)
                params = parse_qs(url.query, keep_blank_values=True)
                if host in _GOOGLE and (url.path == "/maps" or url.path.startswith("/maps/")):
                    queries = params.get("q", []) + params.get("query", [])
                    match = _COORDINATES.fullmatch(queries[0].strip()) if len(queries) == 1 else None
                    return DeliveryPinRequest(_point(*match.groups()) if match else None)
                if host in _OSM:
                    lat, lng = params.get("mlat", []), params.get("mlon", [])
                    if len(lat) == len(lng) == 1:
                        return DeliveryPinRequest(_point(lat[0].strip(), lng[0].strip()))
                return DeliveryPinRequest(None)
        except ValueError:
            return DeliveryPinRequest(None) if command else None
    if command or _ADDRESS.match(text):
        return DeliveryPinRequest(None)
    return None


def _point(lat: str, lng: str) -> DeliveryPoint | None:
    if not _NUMBER.fullmatch(lat) or not _NUMBER.fullmatch(lng):
        return None
    latitude, longitude = Decimal(lat), Decimal(lng)
    if not (-90 <= latitude <= 90 and -180 <= longitude <= 180):
        return None
    return DeliveryPoint(lat=float(round(latitude, 6)), lng=float(round(longitude, 6)))
