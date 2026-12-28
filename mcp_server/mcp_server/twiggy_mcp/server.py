import json
from collections.abc import AsyncIterator, Callable
from contextlib import asynccontextmanager
from typing import Annotated, Any, Literal
from uuid import UUID

import jwt
from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, JSONResponse, Response, StreamingResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from fastapi.staticfiles import StaticFiles
from fastmcp import FastMCP
from langchain_core.language_models import BaseChatModel
from pydantic import BaseModel, ConfigDict, Field, SecretStr, StrictInt, StrictStr, StringConstraints, field_validator

from .auth import TwiggyVerifier, user_claims
from .chat import (
    ChatRequest, Genie, is_local_cancellation_turn, is_local_checkout_turn, is_local_profile_turn,
    requested_cart_action, requested_catalogue_intent, requested_displayed_dish,
)
from .chat_cart import eta_limit_intent
from .chat_profile import ChatProfile, PreferredSpiceLevel
from .chat_tracking import is_order_tracking_request
from .commerce import Commerce, CommerceError
from .config import Settings
from .explore import register_explore_routes
from .guardrails import immediate_reply
from .group_conversation import register_group_conversation
from .group_orders import register_group_routes
from .memory import PreferenceMemory
from .models import PositiveEtaMinutes, Profile as CommerceProfile
from .order_history import register_order_routes
from .recommendations import WelcomeRecommendations, recommend_dishes
from .tools import register_tools
from .weather import LocalWeather, WeatherClient


BEARER = HTTPBearer(auto_error=False)
Credential = Annotated[HTTPAuthorizationCredentials | None, Depends(BEARER)]
NO_STORE = {"Cache-Control": "no-store"}
DisplayName = Annotated[str, StringConstraints(max_length=80, pattern=r"^[^\x00-\x1f\x7f-\x9f]*$")]
AddressText = Annotated[str, StringConstraints(max_length=500)]
Latitude = Annotated[float, Field(ge=-90, le=90)]
Longitude = Annotated[float, Field(ge=-180, le=180)]
City = Annotated[str, StringConstraints(min_length=1, max_length=120)]
Diet = Literal["veg", "jain", "eggetarian", "nonveg"]
Allergens = Annotated[list[Annotated[str, StringConstraints(min_length=1, max_length=32)]], Field(max_length=100)]
Budget = Annotated[float, Field(ge=0, allow_inf_nan=False)]
ProfileRevision = Annotated[StrictInt, Field(ge=0)]


class Credentials(BaseModel):
    email: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=254)]
    password: SecretStr

    def commerce_payload(self) -> dict[str, Any]:
        return {**self.model_dump(exclude={"password"}, exclude_none=True),
                "password": self.password.get_secret_value()}


class Profile(BaseModel):
    city: City
    diet: Diet
    allergens: Allergens
    budget: Budget


class SignupProfile(Profile):
    displayName: DisplayName | None = None
    addressText: AddressText | None = None
    lat: Latitude | None = None
    lng: Longitude | None = None


class Signup(Credentials):
    profile: SignupProfile


class SignupOptions(BaseModel):
    cities: list[str]
    allergens: list[str]


class ProfileContactFields(BaseModel):
    displayName: DisplayName | None = None
    addressText: AddressText | None = None
    lat: Latitude | None = None
    lng: Longitude | None = None


class AccountProfile(ProfileContactFields):
    city: City | None = None
    diet: Diet | None = None
    budget: Budget | None = None
    allergens: Allergens = Field(default_factory=list)
    profileRevision: ProfileRevision | None = None
    preferredSpiceLevel: PreferredSpiceLevel | None = None
    defaultMaxEtaMinutes: PositiveEtaMinutes | None = None


class AccountProfilePatch(ProfileContactFields):
    model_config = ConfigDict(extra="forbid")

    city: City | None = None
    diet: Diet | None = None
    budget: Budget | None = None
    allergens: Allergens | None = None
    expectedProfileRevision: ProfileRevision | None = None
    preferredSpiceLevel: PreferredSpiceLevel | None = None
    defaultMaxEtaMinutes: PositiveEtaMinutes | None = None

    @field_validator("city", "diet", "budget", "allergens", "expectedProfileRevision")
    @classmethod
    def require_value_when_provided(cls, value: Any) -> Any:
        if value is None:
            raise ValueError("Omit this field to keep its current value")
        return value


class McpTokenExpiry(BaseModel):
    model_config = ConfigDict(extra="forbid")

    durationDays: StrictInt | None = None
    expiresAt: StrictStr | None = None


def create_app(
    settings: Settings, *, commerce: Commerce | None = None, weather: WeatherClient | None = None,
    model_factory: Callable[[], BaseChatModel] | None = None,
) -> FastAPI:
    commerce = commerce or Commerce(settings.gateway_url)
    weather = weather or WeatherClient()
    mcp = FastMCP("Twiggy", auth=TwiggyVerifier(settings.signing_key, commerce))
    profile_updates = ChatProfile(commerce, PreferenceMemory(commerce), settings.signing_key)
    register_tools(mcp, commerce, weather, profile_updates)
    mcp_app = mcp.http_app(path="/mcp", stateless_http=True, json_response=True)
    genie = Genie(settings, commerce, mcp_app=mcp_app, model_factory=model_factory, profile=profile_updates)

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        try:
            async with mcp_app.lifespan(application):
                yield
        finally:
            await commerce.close()
            await weather.close()

    app = FastAPI(title="Twiggy Genie", lifespan=lifespan)

    def signed_in(credential: Credential) -> tuple[str, str]:
        if credential is not None:
            token = credential.credentials
            try:
                return token, user_claims(token, settings.signing_key, "twiggy-commerce")["sub"]
            except jwt.InvalidTokenError:
                pass
        raise HTTPException(status_code=401, detail="Sign in to Twiggy to continue.",
                            headers={"WWW-Authenticate": "Bearer", **NO_STORE})

    @app.exception_handler(CommerceError)
    async def commerce_error(_request: Request, error: CommerceError) -> JSONResponse:
        return JSONResponse({"code": error.code, "message": str(error)}, status_code=error.status, headers=NO_STORE)

    register_group_routes(app, commerce, signed_in)
    register_group_conversation(app, commerce, signed_in, genie)
    register_explore_routes(app, commerce, signed_in)
    register_order_routes(app, commerce, signed_in, settings.signing_key)

    @app.get("/health")
    async def health() -> dict[str, str]:
        return {"status": "up"}

    @app.post("/api/eval/token")
    async def eval_token(profile: Profile) -> JSONResponse:
        data = await commerce.request(None, "POST", "/api/eval/token", body=profile.model_dump())
        return JSONResponse(data, headers=NO_STORE)

    @app.post("/genie/auth/signup", status_code=201)
    async def signup(credentials: Signup) -> JSONResponse:
        data = await commerce.request(None, "POST", "/api/auth/signup", body=credentials.commerce_payload())
        return JSONResponse(data, status_code=201, headers=NO_STORE)

    @app.get("/genie/signup-options")
    async def signup_options(response: Response) -> SignupOptions:
        response.headers.update(NO_STORE)
        data = await commerce.request(None, "GET", "/api/signup/options")
        return SignupOptions.model_validate(data)

    @app.post("/genie/auth/login")
    async def login(credentials: Credentials) -> JSONResponse:
        data = await commerce.request(None, "POST", "/api/auth/login", body=credentials.commerce_payload())
        return JSONResponse(data, headers=NO_STORE)

    @app.get("/genie/profile")
    async def account_profile(
        identity: Annotated[tuple[str, str], Depends(signed_in)], response: Response,
    ) -> AccountProfile:
        response.headers.update(NO_STORE)
        return AccountProfile.model_validate(await commerce.profile(identity[0]))

    @app.patch("/genie/profile")
    async def update_account_profile(
        request: AccountProfilePatch, identity: Annotated[tuple[str, str], Depends(signed_in)], response: Response,
    ) -> AccountProfile:
        response.headers.update(NO_STORE)
        profile = await commerce.request(identity[0], "PATCH", "/api/profile", body=request.model_dump(exclude_unset=True))
        return AccountProfile.model_validate(profile)

    @app.get("/genie/cart")
    async def cart(identity: Annotated[tuple[str, str], Depends(signed_in)]) -> JSONResponse:
        return JSONResponse(await commerce.request(identity[0], "GET", "/api/cart"), headers=NO_STORE)

    @app.get("/genie/recommendations")
    async def recommendations(
        identity: Annotated[tuple[str, str], Depends(signed_in)], response: Response,
    ) -> WelcomeRecommendations:
        response.headers.update(NO_STORE)
        return await recommend_dishes(commerce, genie.memory, identity[0], weather.for_profile,
                                      prefer_meal_period=True)

    @app.get("/genie/weather")
    async def local_weather(identity: Annotated[tuple[str, str], Depends(signed_in)], response: Response) -> LocalWeather:
        response.headers.update(NO_STORE)
        profile = CommerceProfile.model_validate(await commerce.profile(identity[0]))
        return await weather.for_profile(profile)

    @app.get("/genie/mcp-token")
    async def mcp_token_status(identity: Annotated[tuple[str, str], Depends(signed_in)]) -> JSONResponse:
        data = await commerce.request(identity[0], "GET", "/api/mcp-token")
        return JSONResponse(data, headers=NO_STORE)

    @app.post("/genie/mcp-token", status_code=201)
    async def generate_mcp_token(
        expiry: McpTokenExpiry, identity: Annotated[tuple[str, str], Depends(signed_in)]
    ) -> JSONResponse:
        data = await commerce.request(identity[0], "POST", "/api/mcp-token", body=expiry.model_dump(exclude_none=True))
        return JSONResponse(data, status_code=201, headers=NO_STORE)

    @app.delete("/genie/mcp-token", status_code=204)
    async def revoke_mcp_token(identity: Annotated[tuple[str, str], Depends(signed_in)]) -> Response:
        await commerce.request(identity[0], "DELETE", "/api/mcp-token")
        return Response(status_code=204, headers=NO_STORE)

    @app.get("/genie/memory")
    async def memory(identity: Annotated[tuple[str, str], Depends(signed_in)]) -> JSONResponse:
        summaries = await genie.memory.list_summaries(identity[0])
        return JSONResponse([summary.model_dump(mode="json") for summary in summaries], headers=NO_STORE)

    @app.delete("/genie/memory/{conversation_id}", status_code=204)
    async def forget(conversation_id: UUID, identity: Annotated[tuple[str, str], Depends(signed_in)]) -> Response:
        await genie.memory.delete(identity[0], conversation_id)
        return Response(status_code=204, headers=NO_STORE)

    @app.post("/genie/chat")
    async def chat(body: ChatRequest, identity: Annotated[tuple[str, str], Depends(signed_in)]) -> StreamingResponse:
        if (not settings.gemini_api_key and body.selectedDishes is None and body.cartControl is None
                and not is_local_checkout_turn(body)
                and not is_local_cancellation_turn(body)
                and not is_local_profile_turn(body)
                and body.pendingDishAddConfirmation is None
                and requested_displayed_dish(body) is None
                and not is_order_tracking_request(body.message)
                and requested_cart_action(body) is None
                and eta_limit_intent(body.message) is None
                and immediate_reply(body.message, body.reply_language) is None):
            intent = requested_catalogue_intent(body)
            if intent is None or intent.result_count is None:
                raise HTTPException(503, "Genie chat requires a server-side GEMINI_API_KEY.", headers=NO_STORE)

        async def sse() -> AsyncIterator[str]:
            async for event in genie.stream(body, *identity):
                yield f"data: {json.dumps(event, ensure_ascii=False)}\n\n"

        return StreamingResponse(sse(), media_type="text/event-stream", headers={
            "Cache-Control": "no-store, no-transform",
            "X-Accel-Buffering": "no",
        })

    @app.get("/", include_in_schema=False)
    @app.get("/genie", include_in_schema=False)
    @app.get("/genie/", include_in_schema=False)
    @app.get("/genie/connect", include_in_schema=False)
    @app.get("/genie/connect/", include_in_schema=False)
    @app.get("/genie/group-order", include_in_schema=False)
    @app.get("/genie/group-order/", include_in_schema=False)
    @app.get("/genie/explore", include_in_schema=False)
    @app.get("/genie/explore/", include_in_schema=False)
    @app.get("/genie/my-orders", include_in_schema=False)
    @app.get("/genie/my-orders/", include_in_schema=False)
    async def web() -> FileResponse:
        index = settings.frontend_dist / "index.html"
        if not index.is_file():
            raise HTTPException(
                status_code=503,
                detail="Build the Genie web app from the Frontend directory with npm ci and npm run build.",
                headers=NO_STORE,
            )
        return FileResponse(index, headers={"Cache-Control": "no-cache"})

    app.mount("/genie/assets", StaticFiles(directory=settings.frontend_dist / "assets", check_dir=False), name="genie-assets")
    app.mount("/", mcp_app, name="mcp")
    return app

