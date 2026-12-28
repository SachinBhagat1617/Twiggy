import unittest

from twiggy_mcp.guardrails import should_offer_weather_tool


class WeatherIntentTest(unittest.TestCase):
    def test_exposes_weather_for_explicit_local_conditions(self):
        for message in (
            "What's the weather like in Bengaluru?",
            "What's the temperature right now?",
            "What can I eat in this weather?",
            "Show me the current temperature. Also find vegetarian breakfast.",
            "Aaj ka mausam kaisa hai?",
            "Mausam ke hisaab se kya khaun?",
            "आज का तापमान कितना है?",
        ):
            with self.subTest(message=message):
                self.assertTrue(should_offer_weather_tool(message))

    def test_exposes_weather_for_open_ended_food_suggestions(self):
        for message in (
            "What should I have today?",
            "suggest me something",
            "Could you recommend something?",
            "I don’t know what to eat",
            "Can you suggest something to eat?",
            "Aaj kya khaaun?",
            "Mujhe nahi pata kya khaun",
            "आज क्या खाऊँ?",
        ):
            with self.subTest(message=message):
                self.assertTrue(should_offer_weather_tool(message))

    def test_keeps_weather_out_of_specific_food_or_order_requests(self):
        for message in (
            "I want to have some breakfast",
            "Find South Indian food",
            "Suggest something under ₹300",
            "Show me the paneer dosa",
            "Vegetarian lunch without peanuts",
            "What can I eat under ₹300?",
            "What should I eat? It must be Jain.",
            "Find me dinner that arrives in 30 minutes",
            "What is the temperature of my soup?",
            "Aaj kya khaun under 300?",
            "Track my order",
        ):
            with self.subTest(message=message):
                self.assertFalse(should_offer_weather_tool(message))
