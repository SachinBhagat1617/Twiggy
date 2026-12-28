import unittest

from twiggy_mcp.chat_catalogue import ShownDish
from twiggy_mcp.dish_selection import resolve_displayed_dish


DOSA = ShownDish(dish_id="D001", name="Masala Dosa", restaurant_name="Dosa Corner")
OTHER_DOSA = ShownDish(dish_id="D002", name="Masala Dosa (Regular)", restaurant_name="Chaat Hub")
IDLI = ShownDish(dish_id="D003", name="Idli Sambar", restaurant_name="Chaat Hub")


class DishSelectionTest(unittest.TestCase):
    def test_resolves_an_exact_dish_from_the_menu(self):
        result = resolve_displayed_dish("Could you please add  MASALA dosa from the menu to my cart?", [DOSA, IDLI])
        self.assertEqual((result.kind, result.options), ("match", (DOSA,)))

    def test_variants_and_restaurants_are_kept_distinct(self):
        displayed = [DOSA, OTHER_DOSA, IDLI]
        ambiguous = resolve_displayed_dish("Add the Masala Dosa", displayed)
        self.assertEqual((ambiguous.kind, ambiguous.options), ("clarify", (DOSA, OTHER_DOSA)))

        specific = resolve_displayed_dish("Add Masala Dosa from Chaat Hub", displayed)
        self.assertEqual((specific.kind, specific.options), ("match", (OTHER_DOSA,)))

    def test_ordinals_follow_the_shown_order_and_the_narrowed_prompt(self):
        displayed = [IDLI, DOSA, OTHER_DOSA]
        selected = resolve_displayed_dish("Add the second one", displayed)
        self.assertEqual((selected.kind, selected.options), ("match", (DOSA,)))
        unresolved = resolve_displayed_dish("Add option 4", displayed)
        self.assertEqual(unresolved.kind, "missing")

        choices = [DOSA, OTHER_DOSA]
        for answer in ("2", "the second one", "Add option 2", "Chaat Hub", "The one from Chaat Hub",
                       "Masala Dosa from Chaat Hub"):
            with self.subTest(answer=answer):
                resolved = resolve_displayed_dish(answer, (), choices=choices)
                self.assertEqual((resolved.kind, resolved.options), ("match", (OTHER_DOSA,)))
        self.assertIsNone(resolve_displayed_dish("Add Falafel", (), choices=choices))

    def test_typos_only_propose_candidates(self):
        close = resolve_displayed_dish("Add masla dosa from the menu", [DOSA, IDLI])
        self.assertEqual((close.kind, close.options), ("needs_confirmation", (DOSA,)))
        ambiguous = resolve_displayed_dish("Add masla dosa", [DOSA, OTHER_DOSA, IDLI])
        self.assertEqual((ambiguous.kind, ambiguous.options), ("clarify", (DOSA, OTHER_DOSA)))
        missing = resolve_displayed_dish("Add falafel", [DOSA, OTHER_DOSA, IDLI])
        self.assertEqual((missing.kind, missing.options), ("missing", ()))

    def test_vague_reference_asks_which_dish(self):
        result = resolve_displayed_dish("Add a dish from the menu", [DOSA, IDLI])
        self.assertEqual((result.kind, result.options), ("clarify", (DOSA, IDLI)))
        single = resolve_displayed_dish("Add a dish from the menu", [DOSA])
        self.assertEqual((single.kind, single.options), ("needs_confirmation", (DOSA,)))

    def test_venue_with_extra_constraints_does_not_add_a_generic_or_numbered_choice(self):
        for message in ("Add a dish from Dosa Corner without dairy", "Add the first one from Dosa Corner under ₹100"):
            with self.subTest(message=message):
                self.assertIsNone(resolve_displayed_dish(message, [DOSA]))

    def test_new_quantities_and_constraints_do_not_use_the_single_serving_path(self):
        for message in (
            "Add 2 Masala Dosas", "Add three Masala Dosas", "Add Masala Dosa for two",
            "Add Masala Dosa under ₹400", "Add Masala Dosa without peanuts", "Add Masala Dosa and Idli Sambar",
            "Add Masala Dosa from Dosa Corner within 30 minutes", "Remove Masala Dosa", "Yes",
        ):
            with self.subTest(message=message):
                self.assertIsNone(resolve_displayed_dish(message, [DOSA, IDLI]))

        self.assertIsNone(resolve_displayed_dish("Add Masala Dosa", []))
