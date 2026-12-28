import base64
import binascii
import os
from dataclasses import dataclass, field
from pathlib import Path

from dotenv import load_dotenv


DEFAULT_GEMINI_MODEL = "gemini-3.1-flash-lite"
SERVICE_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_FRONTEND_DIST = SERVICE_ROOT.parent / "Frontend" / "dist"


@dataclass(frozen=True)
class Settings:
    signing_key: bytes = field(repr=False)
    gateway_url: str = "http://127.0.0.1:8080"
    mcp_url: str | None = None
    gemini_api_key: str | None = field(default=None, repr=False)
    gemini_model: str = DEFAULT_GEMINI_MODEL
    frontend_dist: Path = DEFAULT_FRONTEND_DIST
    gemini_max_concurrency: int = 3
    gemini_requests_per_minute: int = 60
    gemini_queue_timeout_seconds: int = 5
    gemini_circuit_failure_threshold: int = 4
    gemini_circuit_cooldown_seconds: int = 30

    @classmethod
    def from_env(cls) -> "Settings":
        load_dotenv(SERVICE_ROOT / ".env")
        try:
            signing_key = base64.b64decode(os.environ.get("TWIGGY_JWT_SECRET", ""), validate=True)
        except (binascii.Error, ValueError) as exc:
            raise RuntimeError("TWIGGY_JWT_SECRET must be a Base64-encoded key") from exc
        if len(signing_key) < 32:
            raise RuntimeError("TWIGGY_JWT_SECRET must decode to at least 32 bytes and match Spring")

        frontend_dist = os.environ.get("TWIGGY_FRONTEND_DIST")
        return cls(
            signing_key=signing_key,
            gateway_url=os.environ.get("TWIGGY_GATEWAY_URL", "http://127.0.0.1:8080"),
            mcp_url=os.environ.get("TWIGGY_MCP_URL") or None,
            gemini_api_key=os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY"),
            gemini_model=os.environ.get("GEMINI_MODEL", DEFAULT_GEMINI_MODEL),
            frontend_dist=SERVICE_ROOT / frontend_dist if frontend_dist else DEFAULT_FRONTEND_DIST,
            gemini_max_concurrency=_positive_int("GEMINI_MAX_CONCURRENCY", 3),
            gemini_requests_per_minute=_positive_int("GEMINI_REQUESTS_PER_MINUTE", 60),
            gemini_queue_timeout_seconds=_positive_int("GEMINI_QUEUE_TIMEOUT_SECONDS", 5),
            gemini_circuit_failure_threshold=_positive_int("GEMINI_CIRCUIT_FAILURE_THRESHOLD", 4),
            gemini_circuit_cooldown_seconds=_positive_int("GEMINI_CIRCUIT_COOLDOWN_SECONDS", 30),
        )


def _positive_int(name: str, default: int) -> int:
    raw = os.environ.get(name)
    if raw is None or not raw.strip():
        return default
    try:
        value = int(raw)
    except ValueError as exc:
        raise RuntimeError(f"{name} must be a positive integer") from exc
    if value < 1:
        raise RuntimeError(f"{name} must be a positive integer")
    return value

