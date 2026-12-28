"""Resolve a request to add a dish using the cards already displayed in chat."""

import re
import unicodedata
from collections.abc import Sequence
from dataclasses import dataclass
from difflib import SequenceMatcher
from typing import Literal

from .chat_catalogue import ShownDish


_ADD = re.compile(r"^(?:(?:can|could|would) you )?(?:please )?add(?: (.+))?$")
_CART_SUFFIX = re.compile(r" (?:to|into) (?:my |the )?cart$")
_MENU_SUFFIX = re.compile(r" (?:from|on) (?:the |this |that )?(?:menu|list|options|cards|results)$")
_ARTICLE = re.compile(r"^(?:the |(?:one|1|a) (?:portion of |serving of )?)")
_VENUE_REPLY = re.compile(r"^(?:(?:the )?one )?from ")
_VARIANT = re.compile(r" \((?:regular|large|special|combo)\)$")
_NUMBERED_CHOICE = re.compile(r"(?:(?:option|dish|item|number) #?|#)([1-9][0-9]?)")
_CHOICE_NOUN = re.compile(r" (?:one|dish|option|item)$")
_ORDINAL_NUMBER = re.compile(r"([1-9][0-9]?)(?:st|nd|rd|th)")
_ORDINALS = {
    ordinal: index
    for index, ordinal in enumerate(
        ("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth",
         "eleventh", "twelfth"), start=1,
    )
}
_GENERAL_REFERENCE = {"", "a dish", "dish", "item", "one", "it", "that", "this", "that dish", "this dish"}
_EXTRA_QUANTITY = re.compile(
    r"^(?:\d+\b|\d+\s*[x×]|zero\b|two\b|three\b|four\b|five\b|six\b|seven\b|eight\b|nine\b|ten\b|"
    r"eleven\b|twelve\b|half a dozen\b|dozen\b|both\b|all\b|each\b|double\b|triple\b)"
    r"|\b(?:\d+|one|two|three|four|five|six) (?:portions?|servings?|people)\b"
    r"| (?:[x×]\s*\d+|for (?:\d+|two|three|four|five|six|seven|eight|nine|ten)(?: people)?)$"
)
_ADDITIONAL_REQUEST = re.compile(
    r"[₹,;]|\b(?:and|or|then|also|but|except|without|no|avoid|excluding|allerg\w*|free|veg|vegetarian|"
    r"jain|eggetarian|nonveg|under|over|above|below|max(?:imum)?|budget|only|within|minutes?|mins?|eta|"
    r"hours?|rupees?|inr|deliver\w*|spic(?:e|y)|mild|fast|quick|before|after|instead|replace|swap|checkout|order|with)\b"
)
_CLOSE_SCORE = 0.82


@dataclass(frozen=True, slots=True)
class DishResolution:
    kind: Literal["match", "clarify", "needs_confirmation", "missing"]
    options: tuple[ShownDish, ...] = ()


def resolve_displayed_dish(
    message: str, shown_dishes: Sequence[ShownDish], *, choices: Sequence[ShownDish] = (),
) -> DishResolution | None:
    """Resolve a single serving from a displayed list, or a reply to a disambiguation prompt."""
    text = _normalize(message).removesuffix(" please")
    if len(text) > 200:
        return None
    command = _ADD.fullmatch(text)
    if command is None:
        return _choose_from_pending(text, choices)
    options = shown_dishes or choices
    if not options:
        return None

    target = _CART_SUFFIX.sub("", " " + (command[1] or "")).strip()
    target = _MENU_SUFFIX.sub("", target)
    target, _, venue = target.partition(" from ")
    target = _ARTICLE.sub("", target)
    venue_key = _name_key(venue)
    candidates = tuple(dish for dish in options if not venue or _name_key(dish.restaurant_name) == venue_key)
    if venue and not candidates and _ADDITIONAL_REQUEST.search(venue):
        return None

    position = _position(target)
    if position is not None:
        numbered_options = choices or options
        if not 1 <= position <= len(numbered_options):
            return DishResolution("missing")
        dish = numbered_options[position - 1]
        if venue and venue_key != _name_key(dish.restaurant_name):
            return DishResolution("missing")
        return DishResolution("match", (dish,))
    if _EXTRA_QUANTITY.search(target):
        return None

    if target in _GENERAL_REFERENCE:
        return _resolution(candidates, confirm=not venue) if candidates else None

    target_key = _name_key(target)
    exact = tuple(dish for dish in candidates if target_key in _dish_name_keys(dish))
    if exact:
        return _resolution(exact)
    if _ADDITIONAL_REQUEST.search(target):
        return None
    close = tuple(dish for dish in candidates if _is_close(target_key, dish))
    if close:
        return _resolution(close, confirm=True)
    return DishResolution("missing") if shown_dishes else None


def _choose_from_pending(text: str, choices: Sequence[ShownDish]) -> DishResolution | None:
    if not choices:
        return None
    choice = _ARTICLE.sub("", text)
    position = int(choice) if re.fullmatch(r"[1-9][0-9]?", choice) else _position(choice)
    if position is not None:
        if 1 <= position <= len(choices):
            return DishResolution("match", (choices[position - 1],))
        return DishResolution("missing")
    text = _VENUE_REPLY.sub("", text)
    target, separator, venue = text.partition(" from ")
    key = _name_key(_ARTICLE.sub("", target))
    if separator:
        venue_key = _name_key(venue)
        matches = tuple(dish for dish in choices
                        if venue_key == _name_key(dish.restaurant_name) and key in _dish_name_keys(dish))
    else:
        matches = tuple(dish for dish in choices
                        if key == _name_key(dish.restaurant_name) or key in _dish_name_keys(dish))
    return _resolution(matches) if matches else None


def _position(text: str) -> int | None:
    text = _CHOICE_NOUN.sub("", text)
    if match := _NUMBERED_CHOICE.fullmatch(text) or _ORDINAL_NUMBER.fullmatch(text):
        return int(match[1])
    return _ORDINALS.get(text)


def _normalize(text: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", text).casefold().replace("’", "'").split()).strip(".?!। ")


def _name_key(text: str) -> str:
    return " ".join(re.findall(r"\w+|&", _normalize(text)))


def _dish_name_keys(dish: ShownDish) -> set[str]:
    name = _normalize(dish.name)
    return {_name_key(name), _name_key(_VARIANT.sub("", name))}


def _is_close(target: str, dish: ShownDish) -> bool:
    return len(target) >= 4 and any(
        SequenceMatcher(None, target, name, autojunk=False).ratio() >= _CLOSE_SCORE
        for name in _dish_name_keys(dish)
    )


def _resolution(options: tuple[ShownDish, ...], *, confirm: bool = False) -> DishResolution:
    if len(options) > 1:
        return DishResolution("clarify", options)
    return DishResolution("needs_confirmation" if confirm else "match", options)
