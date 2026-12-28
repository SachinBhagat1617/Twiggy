from typing import Annotated, Any

from langchain_core.tools import BaseTool, ToolException, tool
from pydantic import Field

from .models import MAX_DISH_CARDS, AllergenCodes, CatalogueId, Dish, DishType, Menu, Minutes, RestaurantSearch, Rupees, WireModel
from .recommendations import BREAKFAST_FOODS


class SelectedCartLimits(WireModel):
    budget_cap: Rupees | None = None
    max_eta_minutes: Minutes | None = None
    exclude_allergens: AllergenCodes | None = None


class ShownDish(WireModel):
    dish_id: CatalogueId
    name: Annotated[str, Field(min_length=1, max_length=500)]
    restaurant_name: Annotated[str, Field(min_length=1, max_length=500)]
    restaurant_id: CatalogueId | None = Field(default=None, exclude_if=lambda value: value is None)
    cart_limits: SelectedCartLimits | None = Field(default=None, exclude_if=lambda value: value is None)


class DishCard(ShownDish):
    restaurant_id: CatalogueId
    price: float
    eta_minutes: int | None
    rating: float | None
    spice_level: int
    veg_type: DishType
    jain_friendly: bool
    reason: str | None = Field(default=None, exclude_if=lambda value: value is None)


def catalogue_cards(tool_name: str, data: dict[str, Any]) -> list[DishCard]:
    if tool_name == "get_menu":
        menu = Menu.model_validate(data)
        if menu.open:
            return [_card(dish, menu.restaurant_id, menu.restaurant_name) for dish in menu.dishes]
        return []
    return [
        _card(dish, restaurant.restaurant_id, restaurant.restaurant_name)
        for restaurant in RestaurantSearch.model_validate(data).restaurants
        for dish in restaurant.matching_dishes
    ]


def breakfast_results(tool_name: str, data: dict[str, Any]) -> dict[str, Any]:
    if tool_name == "get_menu":
        menu = Menu.model_validate(data)
        return menu.model_copy(update={"dishes": _breakfast_dishes(menu.dishes)}).model_dump()
    restaurants = []
    for restaurant in RestaurantSearch.model_validate(data).restaurants:
        dishes = _breakfast_dishes(restaurant.matching_dishes)
        if dishes:
            restaurants.append(restaurant.model_copy(update={"matching_dishes": dishes}))
    return RestaurantSearch(restaurants=restaurants).model_dump()


def show_dishes_tool(available: dict[str, DishCard]) -> BaseTool:
    @tool(response_format="content_and_artifact")
    def show_dishes(
        dish_ids: Annotated[list[CatalogueId], Field(min_length=1, max_length=MAX_DISH_CARDS)],
    ) -> tuple[str, dict[str, Any]]:
        """Display suitable dishes from this turn's search_restaurants or get_menu results as cards in chat."""
        ids = list(dict.fromkeys(dish_ids))
        if any(dish_id not in available for dish_id in ids):
            raise ToolException("Only show dishes from the current turn's open restaurant results.")
        dishes = [available[dish_id].model_dump(mode="json") for dish_id in ids]
        return "The selected dishes are now visible as cards.", {"structured_content": {"dishes": dishes}}

    return show_dishes


def _breakfast_dishes(dishes: list[Dish]) -> list[Dish]:
    return [dish for dish in dishes if BREAKFAST_FOODS.search(dish.name.casefold())]


def _card(dish: Dish, restaurant_id: str, restaurant_name: str) -> DishCard:
    return DishCard(
        dish_id=dish.dish_id,
        name=dish.name,
        restaurant_id=restaurant_id,
        restaurant_name=restaurant_name,
        price=dish.price,
        eta_minutes=dish.eta_minutes,
        rating=dish.rating,
        spice_level=dish.spice_level,
        veg_type=dish.veg_type,
        jain_friendly=dish.jain_friendly,
    )
