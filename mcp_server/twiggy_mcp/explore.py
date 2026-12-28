from collections.abc import Callable
from typing import Annotated

from fastapi import Depends, FastAPI, Query, Response
from pydantic import ConfigDict

from .catalogue import allergen_codes, eligible_dish, search_catalogue, within_delivery_limit
from .commerce import Commerce, CommerceError
from .models import CatalogueId, Dish, Minutes, Profile, Rating, Rupees, SearchText, SpiceLevel, WireModel


PREVIEW_DISHES = 3


class ExploreFilters(WireModel):
    model_config = ConfigDict(extra="forbid")

    query: SearchText | None = None
    cuisine: SearchText | None = None
    max_price: Rupees | None = None
    min_spice: SpiceLevel | None = None
    max_eta_minutes: Minutes | None = None


class ExploreRestaurant(WireModel):
    restaurant_id: CatalogueId
    restaurant_name: str
    cuisine: str
    rating: Rating
    matching_dishes: list[Dish]
    match_count: int


class ExploreResults(WireModel):
    city: str
    has_delivery_point: bool
    cuisines: list[str]
    restaurants: list[ExploreRestaurant]


def register_explore_routes(app: FastAPI, commerce: Commerce, signed_in: Callable[..., tuple[str, str]]) -> None:
    Identity = Annotated[tuple[str, str], Depends(signed_in)]
    Filters = Annotated[ExploreFilters, Query()]

    async def find_matches(token: str, filters: ExploreFilters) -> tuple[Profile, list[ExploreRestaurant]]:
        user = Profile.model_validate(await commerce.profile(token))
        eta_limit = user.delivery_limit(filters.max_eta_minutes)
        if eta_limit is not None and (user.lat is None or user.lng is None):
            raise CommerceError(400, "DELIVERY_LOCATION_REQUIRED", "Set a delivery point in Preferences to filter by ETA.")

        name = (filters.query or "").strip().casefold()
        cuisine = (filters.cuisine or "").strip() or None
        exclusions = allergen_codes(user.allergens)
        budget = user.budget if filters.max_price is None else min(user.budget, filters.max_price)
        restaurants = await search_catalogue(
            commerce, token, user, user.diet, budget, exclusions,
            cuisine=cuisine, minSpice=filters.min_spice, maxEtaMinutes=eta_limit,
        )
        preferred_spice = user.preferred_spice_level if filters.min_spice is None else None
        matches = []
        for restaurant in restaurants:
            restaurant_matches = name in restaurant.restaurant_name.casefold()
            dishes = [
                dish for dish in restaurant.matching_dishes
                if (restaurant_matches or name in dish.name.casefold())
                and eligible_dish(dish, user.diet, exclusions, budget)
                and within_delivery_limit(dish, eta_limit)
            ]
            if dishes:
                if preferred_spice is not None:
                    dishes.sort(key=lambda dish: abs(dish.spice_level - preferred_spice))
                matches.append(ExploreRestaurant(
                    restaurant_id=restaurant.restaurant_id,
                    restaurant_name=restaurant.restaurant_name,
                    cuisine=restaurant.cuisine,
                    rating=restaurant.rating,
                    matching_dishes=dishes,
                    match_count=len(dishes),
                ))
        return user, matches

    @app.get("/genie/catalogue")
    async def browse(identity: Identity, filters: Filters, response: Response) -> ExploreResults:
        user, matches = await find_matches(identity[0], filters)
        response.headers["Cache-Control"] = "no-store"
        return ExploreResults(
            city=user.city,
            has_delivery_point=user.lat is not None and user.lng is not None,
            cuisines=sorted({restaurant.cuisine for restaurant in matches}, key=str.casefold),
            restaurants=[restaurant.model_copy(update={"matching_dishes": restaurant.matching_dishes[:PREVIEW_DISHES]})
                         for restaurant in matches],
        )

    @app.get("/genie/catalogue/{restaurant_id}/menu")
    async def menu(restaurant_id: CatalogueId, identity: Identity, filters: Filters, response: Response) -> ExploreRestaurant:
        _, matches = await find_matches(identity[0], filters)
        for restaurant in matches:
            if restaurant.restaurant_id == restaurant_id:
                response.headers["Cache-Control"] = "no-store"
                return restaurant
        raise CommerceError(404, "MENU_UNAVAILABLE", "This restaurant has no available dishes for your current filters.")
