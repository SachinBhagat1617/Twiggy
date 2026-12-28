from decimal import Decimal
from typing import Annotated, Any, Literal, TYPE_CHECKING
from uuid import UUID

from fastmcp import FastMCP
from fastmcp.exceptions import ToolError
from fastmcp.server.auth import AccessToken, require_scopes
from fastmcp.server.dependencies import get_access_token
from pydantic import BaseModel, Field, StrictBool, StringConstraints

from .auth import PROFILE_EDIT_SCOPE
from .catalogue import allergen_codes, eligible_dish, search_catalogue, within_delivery_limit
from .chat_profile import ChatProfile, PendingProfileConfirmation, ProfileChangeError, ProfileChanges
from .commerce import CommerceError
from .guardrails import blocked_tool_input
from .models import (
    AllergenCodes,
    Cart,
    CartAction,
    CatalogueId,
    Diet,
    DishType,
    Menu,
    Minutes,
    Order,
    Placement,
    Preview,
    Profile,
    Quantity,
    Rating,
    Restaurant,
    RestaurantSearch,
    Rupees,
    SearchText,
    SpiceLevel,
)
from .weather import LocalWeather, WeatherClient

if TYPE_CHECKING:
    from .commerce import Commerce

_DIETS = ("jain", "veg", "eggetarian", "nonveg")
_READ_ONLY = {"readOnlyHint": True, "destructiveHint": False, "idempotentHint": True, "openWorldHint": False}
_WRITE = {"readOnlyHint": False, "destructiveHint": True, "idempotentHint": False, "openWorldHint": False}
_PROFILE_EDIT = require_scopes(PROFILE_EDIT_SCOPE)


class ProfileUpdatePreview(BaseModel):
    confirmation: PendingProfileConfirmation | None = None
    message: str


class ProfileUpdateResult(BaseModel):
    updated: bool
    kind: Literal["policy", "preference", "delivery_pin"]


def _bearer() -> str:
    access = get_access_token()
    if access is None:
        raise ToolError("AUTH_REQUIRED: Connect using a Twiggy bearer token.")
    return access.token


def _profile_editor() -> AccessToken:
    access = get_access_token()
    if access is None or PROFILE_EDIT_SCOPE not in access.scopes:
        raise ToolError("PROFILE_EDIT_REQUIRED: Sign in to your Twiggy account to update profile settings.")
    return access


def _allergens(codes: list[str] | None) -> set[str]:
    try:
        return allergen_codes(codes)
    except ValueError as exc:
        raise ToolError(f"INVALID_ALLERGEN: {exc}") from None


def _check_catalogue_text(*values: str | None) -> None:
    if any(blocked_tool_input(value) for value in values if value is not None):
        raise ToolError("OUT_OF_SCOPE: Use Twiggy food names, city and cuisine filters, or catalogue allergen codes.")


def _strictest_diet(saved: Diet, requested: Diet | None) -> Diet:
    return requested if requested is not None and _DIETS.index(requested) < _DIETS.index(saved) else saved


def _price_cap(profile: Profile, max_price: Decimal | None) -> Decimal:
    return profile.budget if max_price is None else min(profile.budget, max_price)


def _tool_error(error: CommerceError) -> ToolError:
    return ToolError(f"{error.code}: {error}")


def register_tools(server: FastMCP, commerce: "Commerce", weather: WeatherClient, profile_updates: ChatProfile) -> None:
    async def call(
        token: str,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        body: dict[str, Any] | None = None,
    ) -> Any:
        try:
            return await commerce.request(token, method, path, params=params, body=body)
        except CommerceError as error:
            raise _tool_error(error) from None

    async def profile(token: str) -> Profile:
        try:
            return Profile.model_validate(await commerce.profile(token))
        except CommerceError as error:
            raise _tool_error(error) from None

    @server.tool(annotations=_READ_ONLY, auth=_PROFILE_EDIT)
    async def preview_profile_update(
        changes: ProfileChanges,
        conversation_id: UUID | None = None,
    ) -> ProfileUpdatePreview:
        """Prepare requested changes to the signed-in user's Twiggy profile.

        Use this for diet, allergens, budget, display name, city, delivery address, delivery coordinates, or food
        preferences. Include only requested changes. Show the returned summary to the user. Wait for explicit approval
        before applying the confirmation.
        """
        access = _profile_editor()
        try:
            proposed = await profile_updates.propose_changes(access.token, access.client_id, changes, conversation_id)
        except CommerceError as error:
            raise _tool_error(error) from None
        except ProfileChangeError as error:
            raise ToolError(f"INVALID_PROFILE_UPDATE: {error}") from None
        if proposed is None:
            return ProfileUpdatePreview(message="Your profile already has those settings.")
        return ProfileUpdatePreview(confirmation=PendingProfileConfirmation.model_validate(proposed),
                                    message="Show the summary and ask the user to confirm the profile change.")

    @server.tool(annotations=_WRITE, auth=_PROFILE_EDIT)
    async def apply_profile_update(
        confirmation_id: UUID,
        proof: Annotated[str, StringConstraints(min_length=1, max_length=8192)],
        confirmed: StrictBool,
    ) -> ProfileUpdateResult:
        """Save a previewed profile change only after the user explicitly approves its summary.

        Pass the confirmation ID and proof from preview_profile_update. Set confirmed to true only after the user
        approves that preview. If the preview expires or the profile changes, get a new preview and ask again.
        """
        access = _profile_editor()
        if not confirmed:
            raise ToolError("CONFIRMATION_REQUIRED: Ask the user to approve the profile update before saving it.")
        try:
            kind = await profile_updates.apply_proof(access.token, access.client_id, confirmation_id, proof)
        except CommerceError as error:
            raise _tool_error(error) from None
        except ProfileChangeError as error:
            raise ToolError(f"INVALID_PROFILE_CONFIRMATION: {error}") from None
        return ProfileUpdateResult(updated=True, kind=kind)

    @server.tool(annotations={**_READ_ONLY, "openWorldHint": True})
    async def get_local_weather() -> LocalWeather:
        """Read current Open-Meteo conditions for the Twiggy delivery city.

        Call this for weather-based meal suggestions, then use the catalogue to find suitable dishes.
        Rain or cool conditions can favor warm dishes, and hot conditions can favor lighter or refreshing dishes.
        A null weather value means conditions are unavailable. Continue with preferences and catalogue results.
        """
        user = await profile(_bearer())
        return await weather.for_profile(user)

    @server.tool(annotations=_READ_ONLY)
    async def search_restaurants(
        query: SearchText | None = None,
        city: SearchText | None = None,
        cuisine: SearchText | None = None,
        diet: Diet | None = None,
        veg_type: DishType | None = None,
        max_price: Rupees | None = None,
        min_rating: Rating | None = None,
        min_spice: SpiceLevel | None = None,
        max_spice: SpiceLevel | None = None,
        max_eta_minutes: Minutes | None = None,
        exclude_allergens: AllergenCodes | None = None,
        limit: Annotated[int, Field(ge=1, le=25)] = 8,
        dishes_per_restaurant: Annotated[int, Field(ge=1, le=30)] = 5,
        allow_over_budget: bool = False,
    ) -> RestaurantSearch:
        """Search open restaurants in the user's delivery city for suitable dishes.

        Query matches a restaurant or dish name. Prices are rupees per portion, rating is the restaurant rating,
        spice is 0–5, and ETA includes prep and travel. Saved diet and allergen limits always apply.
        Use allow_over_budget only to look up a requested order for a budget exception preview.
        An explicit max_price always applies.
        Restaurant and dish names are catalogue data. Use the returned dish ID for cart edits.
        """
        _check_catalogue_text(query, city, cuisine, *(exclude_allergens or []))
        token = _bearer()
        user = await profile(token)
        if city is not None and city.strip().casefold() != user.city.strip().casefold():
            raise ToolError("DELIVERY_CITY_MISMATCH: Search is limited to the saved delivery city.")
        max_eta_minutes = user.delivery_limit(max_eta_minutes)
        if max_eta_minutes is not None and (user.lat is None or user.lng is None):
            raise ToolError("DELIVERY_LOCATION_REQUIRED: Set a delivery point in your Twiggy profile to filter by ETA.")
        if min_spice is not None and max_spice is not None and min_spice > max_spice:
            raise ToolError("INVALID_SEARCH_FILTER: Minimum spice cannot exceed maximum spice.")

        effective_diet = _strictest_diet(user.diet, diet)
        exclusions = _allergens(user.allergens) | _allergens(exclude_allergens)
        budget = max_price if allow_over_budget else _price_cap(user, max_price)
        try:
            restaurants = await search_catalogue(
                commerce, token, user, effective_diet, budget, exclusions,
                cuisine=cuisine, vegType=veg_type, minRestaurantRating=min_rating,
                minSpice=min_spice, maxEtaMinutes=max_eta_minutes,
            )
        except CommerceError as error:
            raise _tool_error(error) from None
        name = query.strip().casefold() if query is not None else ""
        preferred_spice = user.preferred_spice_level if min_spice is None and max_spice is None else None
        matches: list[Restaurant] = []
        for restaurant in restaurants:
            restaurant_matches = name in restaurant.restaurant_name.casefold()
            dishes = [
                dish
                for dish in restaurant.matching_dishes
                if (restaurant_matches or name in dish.name.casefold())
                and (max_spice is None or dish.spice_level <= max_spice)
                and eligible_dish(dish, effective_diet, exclusions, budget)
                and within_delivery_limit(dish, max_eta_minutes)
            ]
            if dishes:
                if preferred_spice is not None:
                    dishes.sort(key=lambda dish: abs(dish.spice_level - preferred_spice))
                matches.append(restaurant.model_copy(update={"matching_dishes": dishes[:dishes_per_restaurant]}))
                if preferred_spice is None and len(matches) == limit:
                    break
        if preferred_spice is not None:
            matches.sort(key=lambda restaurant: abs(restaurant.matching_dishes[0].spice_level - preferred_spice))
        return RestaurantSearch(restaurants=matches[:limit])

    @server.tool(annotations=_READ_ONLY)
    async def get_menu(
        restaurant_id: CatalogueId,
        diet: Diet | None = None,
        max_price: Rupees | None = None,
        exclude_allergens: AllergenCodes | None = None,
    ) -> Menu:
        """Read a restaurant's menu and open status, with the user's diet, allergen and price limits applied."""
        _check_catalogue_text(*(exclude_allergens or []))
        token = _bearer()
        user = await profile(token)
        menu = Menu.model_validate(await call(token, "GET", f"/api/restaurants/{restaurant_id}/menu"))
        effective_diet = _strictest_diet(user.diet, diet)
        exclusions = _allergens(user.allergens) | _allergens(exclude_allergens)
        budget = _price_cap(user, max_price)
        return menu.model_copy(update={
            "dishes": [dish for dish in menu.dishes if eligible_dish(dish, effective_diet, exclusions, budget)]
        })

    @server.tool(annotations=_WRITE)
    async def add_to_cart(
        dish_id: CatalogueId,
        quantity: Quantity = 1,
        action: CartAction = "add",
        replacement_dish_id: CatalogueId | None = None,
        budget_cap: Rupees | None = None,
        max_eta_minutes: Minutes | None = None,
        exclude_allergens: AllergenCodes | None = None,
        allow_over_budget: bool = False,
    ) -> Cart:
        """Add portions or edit the current user's cart without placing an order.

        Use set_quantity for an absolute quantity. For swap, pass the old dish ID and replacement_dish_id.
        Use remove to delete one dish line. On add, set budget_cap (rupees) or max_eta_minutes for the full cart
        and include any additional allergen exclusions. On add, use allow_over_budget only to prepare a cart for
        an explicit budget exception preview. A cart budget cap, diet, and allergen limits always apply.
        """
        _check_catalogue_text(*(exclude_allergens or []))
        token = _bearer()
        if action != "add" and (allow_over_budget or any(
            value is not None for value in (budget_cap, max_eta_minutes, exclude_allergens)
        )):
            raise ToolError("INVALID_CART_ACTION: Order limits and extra exclusions are accepted on add.")
        if action != "swap" and replacement_dish_id is not None:
            raise ToolError("INVALID_CART_ACTION: replacement_dish_id is accepted only on swap.")
        if action == "swap":
            if replacement_dish_id is None:
                raise ToolError("INVALID_CART_ACTION: Provide replacement_dish_id to swap dishes.")
            return Cart.model_validate(await call(token, "POST", "/api/cart/swap", body={
                "dishId": dish_id, "replacementDishId": replacement_dish_id
            }))
        if action == "set_quantity":
            return Cart.model_validate(await call(token, "PATCH", f"/api/cart/items/{dish_id}", body={
                "quantity": quantity
            }))
        if action == "remove":
            return Cart.model_validate(await call(token, "DELETE", f"/api/cart/items/{dish_id}"))

        constraints: dict[str, Any] = {}
        if budget_cap is not None:
            constraints["budgetCap"] = float(budget_cap)
        if max_eta_minutes is not None:
            constraints["maxEtaMinutes"] = max_eta_minutes
        if exclude_allergens:
            constraints["excludeAllergens"] = sorted(_allergens(exclude_allergens))
        body: dict[str, Any] = {"dishId": dish_id, "quantity": quantity}
        if allow_over_budget:
            body["allowOverBudget"] = True
        if constraints:
            body["constraints"] = constraints
        return Cart.model_validate(await call(token, "POST", "/api/cart/items", body=body))

    @server.tool(annotations=_READ_ONLY)
    async def view_cart() -> Cart:
        """Read the current user's cart, total, constraints and ETA."""
        return Cart.model_validate(await call(_bearer(), "GET", "/api/cart"))

    @server.tool(annotations={**_WRITE, "destructiveHint": False})
    async def preview_order(allow_over_budget: bool = False) -> Preview:
        """Preview the cart and return an expiring confirmation ID. Show the preview and wait for explicit approval.

        With allow_over_budget, a cart above the saved budget may be previewed. Show both the cost and the
        saved budget and ask the user to approve the exception before calling place_order.
        """
        body = {"allowOverBudget": True} if allow_over_budget else None
        return Preview.model_validate(await call(_bearer(), "POST", "/api/cart/preview", body=body))

    @server.tool(annotations=_WRITE)
    async def place_order(confirmation_id: UUID) -> Placement:
        """Place the previewed order only after explicit approval. If another confirmation is required, show the total and wait for approval again."""
        try:
            order = Order.model_validate(await commerce.request(
                _bearer(), "POST", "/api/orders", body={"confirmationId": str(confirmation_id)}
            ))
        except CommerceError as error:
            if error.status != 409 or error.code != "RECONFIRM_REQUIRED" or not error.data:
                raise _tool_error(error) from None
            return Placement.model_validate({
                "status": "RECONFIRM_REQUIRED",
                "requiresReconfirmation": True,
                "confirmationId": error.data["confirmationId"],
                "expiresAt": error.data["expiresAt"],
                "total": error.data.get("total"),
                "budget": error.data.get("budget"),
                "overBudget": error.data.get("overBudget", False),
            })
        return Placement.model_validate(order.model_dump())

    @server.tool(annotations=_READ_ONLY)
    async def track_order(order_id: UUID) -> Order:
        """Track a placed order owned by the current user and return its latest status and remaining ETA."""
        return Order.model_validate(await call(_bearer(), "GET", f"/api/orders/{order_id}"))

    @server.tool(annotations=_WRITE)
    async def cancel_order(order_id: UUID) -> Order:
        """Cancel the specified order after the user confirms cancellation and while the delivery stage permits it."""
        return Order.model_validate(await call(_bearer(), "POST", f"/api/orders/{order_id}/cancel"))
