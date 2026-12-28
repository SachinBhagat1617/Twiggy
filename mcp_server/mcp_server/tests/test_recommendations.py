import unittest
from datetime import UTC, datetime
from unittest.mock import AsyncMock, patch

from twiggy_mcp.commerce import Commerce, CommerceError
from twiggy_mcp.memory import PreferenceMemory
from twiggy_mcp.recommendations import _meal_period, recommend_dishes


def dish(dish_id, name, veg_type, *, allergens=(), price=250):
    return {
        "dishId": dish_id, "name": name, "vegType": veg_type, "jainFriendly": veg_type == "veg",
        "spiceLevel": 2, "price": price, "prepMinutes": 10, "etaMinutes": 25, "allergenCodes": list(allergens),
    }


class DietRecommendationsTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.commerce = AsyncMock(spec=Commerce)
        self.commerce.profile.return_value = {
            "diet": "nonveg", "allergens": ["dairy"], "budget": 500, "city": "Bengaluru",
        }
        self.commerce.request.return_value = [{
            "restaurantId": "R001", "restaurantName": "Test kitchen", "city": "Bengaluru",
            "cuisine": "Indian", "rating": 4.5, "matchingDishes": [
                dish("D001", "Idli", "veg"),
                dish("D002", "Chicken kebab", "nonveg"),
                dish("D003", "Butter chicken", "nonveg", allergens=("dairy",)),
                dish("D004", "Mutton curry", "nonveg", price=550),
                dish("D005", "Fish curry", "nonveg"),
            ],
        }]
        self.memory = AsyncMock(spec=PreferenceMemory)
        self.memory.context.return_value = {
            "savedPreferences": [{"kind": "usual", "value": "Idli"}],
            "recentDeliveredOrders": [{"items": [{"dishId": "D001"}, {"dishId": "D005"}]}],
        }
        self.weather = AsyncMock(return_value=None)

    async def test_nonveg_profile_can_see_safe_vegetarian_and_nonveg_suggestions(self):
        result = await recommend_dishes(self.commerce, self.memory, "token", self.weather)

        suggestions = {item.dish_id: item for item in result.suggestions}
        self.assertEqual(set(suggestions), {"D001", "D002", "D005"})
        self.assertIn("Matches a saved preference", suggestions["D001"].reason)
        self.assertIn("From your past orders", suggestions["D005"].reason)
        self.assertFalse(result.nonveg_fallback)

    async def test_welcome_prioritizes_safe_dishes_for_ist_meal_period(self):
        for utc_hour, period, desired, reason in (
            (1, "breakfast", "D001", "Breakfast pick"),
            (8, "lunch", "D005", "Lunch pick"),
            (15, "snacks", "D002", "Snack pick"),
        ):
            with self.subTest(period=period):
                utc_time = datetime(2026, 12, 27, utc_hour, tzinfo=UTC)
                with patch("twiggy_mcp.recommendations.datetime") as clock:
                    clock.now.side_effect = utc_time.astimezone
                    result = await recommend_dishes(self.commerce, self.memory, "token", self.weather,
                                                    prefer_meal_period=True)

                self.assertEqual(result.model_dump()["mealPeriod"], period)
                self.assertEqual(result.suggestions[0].dish_id, desired)
                self.assertIn(reason, result.suggestions[0].reason)
                self.assertEqual({item.veg_type for item in result.suggestions}, {"veg", "nonveg"})
                self.assertFalse({item.dish_id for item in result.suggestions} & {"D003", "D004"})

    def test_meal_period_boundaries(self):
        self.assertEqual([_meal_period(hour) for hour in (0, 4, 5, 10, 11, 17, 18, 23)], [
            "snacks", "snacks", "breakfast", "breakfast", "lunch", "lunch", "snacks", "snacks",
        ])

    async def test_broad_suggestions_keep_both_diet_types_when_preferences_favor_one(self):
        restaurant = self.commerce.request.return_value[0]
        base_dishes = restaurant["matchingDishes"]
        for diet, added in (
            ("veg", [dish("D006", "Dosa", "veg"), dish("D007", "Samosa", "veg")]),
            ("nonveg", [dish("D006", "Chicken rice", "nonveg"), dish("D007", "Fish fry", "nonveg")]),
        ):
            with self.subTest(diet=diet):
                dishes = base_dishes + added
                restaurant["matchingDishes"] = dishes
                self.memory.context.return_value["savedPreferences"] = [
                    {"kind": "usual", "value": item["name"]} for item in dishes
                    if item["vegType"] == diet
                ]

                result = await recommend_dishes(self.commerce, self.memory, "token", self.weather)

                self.assertEqual(len(result.suggestions), 3)
                self.assertEqual({item.veg_type for item in result.suggestions}, {"veg", "nonveg"})
                self.assertFalse({item.dish_id for item in result.suggestions} & {"D003", "D004"})
                self.assertFalse(result.nonveg_fallback)

    async def test_broad_suggestions_report_fallback_when_no_nonveg_dish_fits(self):
        self.commerce.profile.return_value["budget"] = 200
        self.commerce.request.return_value[0]["matchingDishes"][0]["price"] = 100

        result = await recommend_dishes(self.commerce, self.memory, "token", self.weather)

        self.assertEqual([item.dish_id for item in result.suggestions], ["D001"])
        self.assertIn("Matches a saved preference", result.suggestions[0].reason)
        self.assertTrue(result.nonveg_fallback)

        requested = await recommend_dishes(self.commerce, self.memory, "token", self.weather, nonveg_only=True)
        self.assertFalse(requested.suggestions)
        self.assertFalse(requested.nonveg_fallback)

    async def test_accepted_nonveg_offer_keeps_only_safe_nonveg_results(self):
        result = await recommend_dishes(self.commerce, self.memory, "token", self.weather, nonveg_only=True)

        self.assertEqual([item.dish_id for item in result.suggestions], ["D005", "D002"])
        params = self.commerce.request.await_args.kwargs["params"]
        self.assertEqual(params["vegType"], "nonveg")
        self.assertEqual(params["excludeAllergens"], ["dairy"])
        self.assertEqual(params["maxPrice"], "500")

    async def test_cart_eta_limit_excludes_late_dishes_and_dishes_without_a_delivery_estimate(self):
        self.commerce.profile.return_value.update({"lat": 12.97, "lng": 77.59})
        idli, kebab, _, _, fish = self.commerce.request.return_value[0]["matchingDishes"]
        idli["etaMinutes"] = 31
        kebab["etaMinutes"] = None
        fish["etaMinutes"] = 30

        result = await recommend_dishes(self.commerce, self.memory, "token", self.weather, max_eta_minutes=30)

        self.assertEqual([item.dish_id for item in result.suggestions], ["D005"])
        self.assertEqual(result.suggestions[0].eta_minutes, 30)
        self.assertEqual(self.commerce.request.await_args.kwargs["params"]["maxEtaMinutes"], 30)

    async def test_no_eta_limit_leaves_the_catalogue_filter_unset(self):
        await recommend_dishes(self.commerce, self.memory, "token", self.weather)

        self.assertNotIn("maxEtaMinutes", self.commerce.request.await_args.kwargs["params"])

    async def test_saved_delivery_limit_and_spice_preference_shape_recommendations(self):
        self.commerce.profile.return_value.update({"lat": 12.97, "lng": 77.59,
                                                  "defaultMaxEtaMinutes": 30, "preferredSpiceLevel": 5})
        idli, kebab, butter_chicken, _, fish = self.commerce.request.return_value[0]["matchingDishes"]
        idli.update(etaMinutes=23, spiceLevel=1)
        kebab.update(etaMinutes=20, spiceLevel=5)
        butter_chicken.update(etaMinutes=20, spiceLevel=5)
        fish.update(etaMinutes=31, spiceLevel=5)

        result = await recommend_dishes(self.commerce, self.memory, "token", self.weather, max_eta_minutes=40)

        self.assertEqual([item.dish_id for item in result.suggestions], ["D002", "D001"])
        self.assertIn("Matches your spice preference", result.suggestions[0].reason)
        self.assertEqual(self.commerce.request.await_args.kwargs["params"]["maxEtaMinutes"], 30)

    async def test_eta_filter_requires_a_delivery_pin_before_searching(self):
        with self.assertRaises(CommerceError) as error:
            await recommend_dishes(self.commerce, self.memory, "token", self.weather, max_eta_minutes=30)
        self.assertEqual(error.exception.code, "DELIVERY_LOCATION_REQUIRED")
        self.commerce.request.assert_not_awaited()

    async def test_nonveg_offer_does_not_override_saved_vegetarian_policy(self):
        self.commerce.profile.return_value["diet"] = "veg"

        result = await recommend_dishes(self.commerce, self.memory, "token", self.weather, nonveg_only=True)

        self.assertFalse(result.suggestions)
        self.assertEqual(self.commerce.request.await_args.kwargs["params"]["diet"], "veg")
