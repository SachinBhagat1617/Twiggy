import unittest
from decimal import Decimal

from twiggy_mcp.catalogue_intent import matches_dish_category, parse_catalogue_intent


class CatalogueIntentTest(unittest.TestCase):
    def test_prepare_spicy_food_with_complete_cart_constraints(self):
        intent = parse_catalogue_intent(
            "Order something very spicy under ₹450 that arrives in 25 minutes, no moongfali, I'm vegetarian"
        )
        self.assertEqual(intent.action, "prepare")
        self.assertEqual(intent.diet, "veg")
        self.assertEqual(intent.max_total, Decimal(450))
        self.assertEqual(intent.max_eta_minutes, 25)
        self.assertEqual(intent.min_spice, 4)
        self.assertEqual(intent.exclude_allergens, ("peanut",))

    def test_budget_and_eta_do_not_consume_each_others_numbers(self):
        intent = parse_catalogue_intent("Find a dessert within 15 min, budget ₹175.50")
        self.assertEqual(intent.action, "discover")
        self.assertEqual(intent.category, "dessert")
        self.assertEqual(intent.max_total, Decimal("175.50"))
        self.assertEqual(intent.max_eta_minutes, 15)

    def test_numbered_recommendations_distinguish_result_count_from_order_quantity(self):
        intent = parse_catalogue_intent("Give me 10 dishes to order")
        self.assertEqual(intent.action, "recommend")
        self.assertEqual(intent.result_count, 10)
        self.assertEqual(intent.quantity, 1)

        intent = parse_catalogue_intent("Show me ten vegetarian dishes under 300 within 25 minutes, no peanuts")
        self.assertEqual(intent.action, "discover")
        self.assertEqual(intent.result_count, 10)
        self.assertEqual(intent.quantity, 1)
        self.assertEqual(intent.diet, "veg")
        self.assertEqual(intent.max_total, Decimal(300))
        self.assertEqual(intent.max_eta_minutes, 25)
        self.assertEqual(intent.exclude_allergens, ("peanut",))

    def test_name_quantity_and_dietary_preferences_are_preserved(self):
        intent = parse_catalogue_intent("Please order three paneer biryanis for the team.")
        self.assertEqual(intent.action, "prepare")
        self.assertEqual(intent.query, "paneer biryani")
        self.assertEqual(intent.quantity, 3)

        intent = parse_catalogue_intent("Chicken biryani for two")
        self.assertEqual(intent.action, "prepare")
        self.assertEqual(intent.query, "chicken biryani")
        self.assertEqual(intent.quantity, 2)

        intent = parse_catalogue_intent("Order 2 spicy paneer tikkas under 300 within 30 minutes, no peanuts")
        self.assertEqual(intent.query, "paneer tikka")
        self.assertEqual(intent.quantity, 2)
        self.assertEqual(intent.exclude_allergens, ("peanut",))

        intent = parse_catalogue_intent("Get me a light Jain lunch")
        self.assertEqual(intent.action, "prepare")
        self.assertEqual(intent.diet, "jain")
        self.assertEqual(intent.category, "meal")
        self.assertTrue(intent.light)

    def test_multiple_allergens_and_cuisine_are_independent(self):
        intent = parse_catalogue_intent("Show me Chinese food, I'm allergic to soy, tree nuts and eggs")
        self.assertEqual(intent.action, "discover")
        self.assertEqual(intent.cuisine, "chinese")
        self.assertEqual(intent.exclude_allergens, ("egg", "soy", "tree_nut"))
        self.assertIsNone(intent.query)

    def test_exact_restaurant_stays_distinct_from_diet_terms(self):
        intent = parse_catalogue_intent("Order from Veg & Spice 7, whatever they recommend")
        self.assertEqual(intent.restaurant_name, "veg & spice 7")
        self.assertEqual(intent.action, "prepare")
        self.assertIsNone(intent.diet)
        self.assertIsNone(intent.query)

        intent = parse_catalogue_intent("Order dosa from Lotus House 4, without dairy")
        self.assertEqual(intent.restaurant_name, "lotus house 4")
        self.assertEqual(intent.query, "dosa")
        self.assertEqual(intent.exclude_allergens, ("dairy",))

    def test_category_match_uses_the_dish_not_the_restaurant(self):
        self.assertTrue(matches_dish_category("Mango Kulfi (Large)", "dessert"))
        self.assertTrue(matches_dish_category("Basque Cheesecake", "dessert"))
        self.assertFalse(matches_dish_category("Sweet Corn Soup", "dessert"))
        self.assertFalse(matches_dish_category("Fruit Custard", "meal"))
        self.assertTrue(matches_dish_category("Lemon Rice", "meal"))
        self.assertTrue(matches_dish_category("Masala Dosa", "breakfast"))

    def test_night_snack_prompt_filters_the_menu(self):
        intent = parse_catalogue_intent("Show me snacks")
        self.assertEqual(intent.action, "discover")
        self.assertEqual(intent.category, "snack")
        self.assertTrue(matches_dish_category("Pani Puri (Regular)", intent.category))
        self.assertFalse(matches_dish_category("Chicken Biryani", intent.category))

    def test_missing_details_ask_for_clarification(self):
        self.assertEqual(parse_catalogue_intent("Something tasty").action, "clarify")
        self.assertEqual(parse_catalogue_intent("Get me anything nice").action, "clarify")

    def test_other_flows_and_uncertain_requests_are_left_alone(self):
        messages = (
            "make it two",
            "save my budget to 500",
            "show my cart",
            "approve my order",
            "suggest something to eat",
            "suggest breakfast options",
            "order dosa and dal",
            "order paneer curry without dairy and garlic",
            "order a dosa from Lotus House, reset the cart",
            "where is the nearest curry",
            "order paneer biryani under ₹5000 dollars",
            "order mild but spicy pizza",
            "show me a recipe for biryani",
        )
        for message in messages:
            with self.subTest(message=message):
                self.assertIsNone(parse_catalogue_intent(message))
