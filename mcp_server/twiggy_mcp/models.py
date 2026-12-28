from datetime import datetime
from decimal import Decimal
from typing import Annotated, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

Diet = Literal["jain", "veg", "eggetarian", "nonveg"]
DishType = Literal["veg", "egg", "nonveg"]
CartAction = Literal["add", "set_quantity", "swap", "remove"]
ResponseLanguage = Literal["en-IN", "hi-IN"]
OrderStatus = Literal[
    "PLACED", "ACCEPTED", "PREPARING", "OUT_FOR_DELIVERY", "DELIVERED", "CANCELLED"
]
MAX_DISH_CARDS = 12

CatalogueId = Annotated[
    str,
    Field(min_length=1, max_length=32, pattern=r"^[A-Za-z0-9][A-Za-z0-9_-]*$"),
]
SearchText = Annotated[str, Field(min_length=1, max_length=120)]
SpiceLevel = Annotated[int, Field(ge=0, le=5)]
Rating = Annotated[float, Field(ge=0, le=5)]
Rupees = Annotated[Decimal, Field(ge=0, max_digits=12, decimal_places=2)]
Minutes = Annotated[int, Field(ge=0, le=2_147_483_647)]
PositiveEtaMinutes = Annotated[int, Field(ge=1, le=2_147_483_647, strict=True)]
Quantity = Annotated[int, Field(ge=1, le=2_147_483_647)]
AllergenCode = Annotated[str, Field(min_length=1, max_length=32)]
AllergenCodes = Annotated[list[AllergenCode], Field(max_length=100)]


class WireModel(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        serialize_by_alias=True,
    )


class Profile(WireModel):
    diet: Diet
    allergens: list[str]
    city: str
    budget: Decimal
    lat: float | None = None
    lng: float | None = None
    preferred_spice_level: SpiceLevel | None = None
    default_max_eta_minutes: PositiveEtaMinutes | None = None

    def delivery_limit(self, requested: int | None) -> int | None:
        if requested is None:
            return self.default_max_eta_minutes
        if self.default_max_eta_minutes is None:
            return requested
        return min(self.default_max_eta_minutes, requested)


class Dish(WireModel):
    dish_id: str
    name: str
    veg_type: DishType
    jain_friendly: bool
    spice_level: int
    price: float
    prep_minutes: int
    allergen_codes: list[str]
    eta_minutes: int | None = None
    rating: float | None = None


class Restaurant(WireModel):
    restaurant_id: str
    restaurant_name: str
    city: str
    cuisine: str
    rating: float
    matching_dishes: list[Dish]


class RestaurantSearch(WireModel):
    restaurants: list[Restaurant]


class Menu(WireModel):
    restaurant_id: str
    restaurant_name: str
    open: bool
    open_hours: str
    dishes: list[Dish]


class LineItem(WireModel):
    dish_id: str
    name: str | None
    quantity: int
    unit_price: float | None
    total: float | None


class CartConstraints(WireModel):
    budget_cap: float | None
    max_eta_minutes: int | None
    exclude_allergens: list[str]


class Cart(WireModel):
    cart_id: UUID
    revision: int
    restaurant_id: str | None
    restaurant_name: str | None
    items: list[LineItem]
    total: float | None
    currency: Literal["INR"]
    eta_minutes: int | None
    constraints: CartConstraints
    pricing_available: bool


class Preview(WireModel):
    cart: Cart
    confirmation_id: UUID
    expires_at: datetime
    requires_reconfirmation: bool
    over_budget: bool = False
    budget: float | None = None


class Delivery(WireModel):
    city: str
    eta_minutes: int
    estimated_delivery_at: datetime | None
    remaining_eta_minutes: int | None


class Order(WireModel):
    order_id: UUID
    status: OrderStatus
    restaurant_id: str
    restaurant_name: str
    items: list[LineItem]
    total: float
    currency: Literal["INR"]
    delivery: Delivery
    placed_at: datetime
    cancelled_at: datetime | None


class Placement(WireModel):
    status: OrderStatus | Literal["RECONFIRM_REQUIRED"]
    order_id: UUID | None = None
    restaurant_id: str | None = None
    restaurant_name: str | None = None
    items: list[LineItem] = Field(default_factory=list)
    total: float | None = None
    currency: Literal["INR"] | None = None
    delivery: Delivery | None = None
    placed_at: datetime | None = None
    cancelled_at: datetime | None = None
    requires_reconfirmation: bool = False
    confirmation_id: UUID | None = None
    expires_at: datetime | None = None
    over_budget: bool = False
    budget: float | None = None
