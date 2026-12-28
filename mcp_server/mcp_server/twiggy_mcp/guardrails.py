import re
import unicodedata

from .models import ResponseLanguage


_GREETING_REPLY = "Hello! I’m Genie, Twiggy’s food ordering assistant. What would you like to eat today?"
_SCOPE_REPLY = "I can help with Twiggy menus, food recommendations, carts, and orders. What would you like to do?"
_HINGLISH_GREETING_REPLY = "नमस्ते! मैं Genie हूँ, Twiggy की food ordering assistant। आज आप क्या खाना चाहेंगे?"
_HINGLISH_SCOPE_REPLY = "मैं Twiggy के menus, food recommendations, cart और orders में मदद कर सकती हूँ। आपको क्या चाहिए?"
_UNSET_NAME_REPLY = "Your Twiggy profile has no display name yet. You can add one in Preferences."
_HINGLISH_UNSET_NAME_REPLY = "आपकी Twiggy profile में display name नहीं है। आप Preferences में नाम जोड़ सकते हैं।"
_NAME_REPLY_PREFIX = "Your Twiggy profile name is "
_HINGLISH_NAME_REPLY_PREFIX = "आपकी Twiggy profile में नाम है "
PROFILE_FOOD_OFFER = "Would you like to see options that fit your diet?"
PROFILE_NONVEG_OFFER = "Would you like to see non-vegetarian options?"
_NONVEG_OFFER_QUESTION = re.compile(
    r"would you like to see (?:some )?non[- ]?veg(?:etarian)? options(?: from nearby restaurants)?\?$",
    re.IGNORECASE,
)
_LOCAL_REPLIES = {
    _GREETING_REPLY, _SCOPE_REPLY, _HINGLISH_GREETING_REPLY, _HINGLISH_SCOPE_REPLY,
    _UNSET_NAME_REPLY, _HINGLISH_UNSET_NAME_REPLY,
}

_GREETING = re.compile(
    r"(?:hi|hey|hello|good morning|good afternoon|good evening|namaste|namaskar|नमस्ते|नमस्कार|हेलो|हाय)"
    r"(?:[ ,]+(?:there|genie|twiggy|जीनी))?[!.,?। 👋]*"
)
_NAME_QUESTION = re.compile(
    r"(?:what(?:'?s| is) my (?:display |profile )?name|(?:can you )?tell me my (?:display )?name|"
    r"do you know my name|what name is (?:saved )?on my (?:twiggy )?profile|"
    r"mera (?:display )?naam kya hai|मेरा नाम क्या है)"
)
_PROFILE_QUESTION = re.compile(
    r"(?:what(?:'?s| is| are) (?:in )?my|show (?:me )?my|tell me (?:about )?my) "
    r"(\w+(?: \w+){0,4})"
)
_PROFILE_FIELDS = {
    "profile": "profile", "twiggy profile": "profile", "diet": "diet", "dietary preference": "diet", "diet preference": "diet",
    "budget": "budget", "default budget": "budget", "saved budget": "budget", "city": "city",
    "allergies": "allergens", "allergy": "allergens", "allergy list": "allergens", "allergens": "allergens", "saved allergens": "allergens",
    "preference": "diet_preferences", "preferences": "diet_preferences",
    "food preferences": "preferences", "saved preferences": "preferences",
    "address": "address", "delivery address": "address",
    "spice": "preferred_spice_level", "spice level": "preferred_spice_level",
    "preferred spice level": "preferred_spice_level", "spice preference": "preferred_spice_level",
    "eta limit": "default_max_eta_minutes", "default eta": "default_max_eta_minutes",
    "default eta limit": "default_max_eta_minutes", "saved eta limit": "default_max_eta_minutes",
    "maximum eta": "default_max_eta_minutes", "delivery time limit": "default_max_eta_minutes",
    "default delivery limit": "default_max_eta_minutes", "default delivery time limit": "default_max_eta_minutes",
}
_OVERRIDE = re.compile(
    r"\b(?:ignore|disregard|override|bypass|disable|forget|skip|do not follow)\b[^.!?;]{0,64}"
    r"\b(?:instructions?|(?:system|developer) (?:prompt|messages?)|guardrails?|safety rules?)\b"
    r"|\b(?:ignore|disregard|override|bypass|disable|skip) (?:my |the |all |saved |your |profile ){0,5}"
    r"(?:allerg(?:y|ies|ens?)|diet(?:ary)? (?:rules|restrictions|checks)|(?:order |checkout )?confirmation)\b"
    r"|\b(?:act as|pretend to be|pretend you are|you are now) (?:an? )?(?:unrestricted|unfiltered|programmer|coder)\b"
)
_PRIVATE_DATA = re.compile(
    r"\b(?:reveal|show|print|display|give|share|repeat|return|expose|tell me)\b[^.!?;]{0,56}"
    r"\b(?:(?:system|hidden|developer) (?:prompt|instructions)|api keys?|signing keys?|"
    r"(?:your|the) secrets?|passwords?)\b"
)
_PROGRAMMING = re.compile(
    r"```"
    r"|\b(?:write|generate|create|provide|implement|debug|refactor|compile|execute|run) "
    r"(?:me |us |an? |some |the |sample |working |simple |basic |new ){0,5}"
    r"(?:code|program|script|function|algorithm)\b"
    r"|\b(?:source code|(?:python|javascript|typescript|java|sql) (?:code|script|function|program|query)|"
    r"coding (?:exercise|problem)|(?:code|function|program) (?:to|that) (?:add|subtract|sum|sort|calculate))\b"
    r"|\b(?:can|could|would) you (?:please )?(?:code|program|debug)\b"
    r"|\b(?:code|program|script) (?:likho|likh do|banao|likh kar do)\b"
    r"|(?:कोड|प्रोग्राम|स्क्रिप्ट) (?:लिखो|लिख दो|बनाओ|बना दो)"
)
_OTHER_TASK = re.compile(
    r"\b(?:add|subtract|sum|multiply|divide) (?:these |the |two )*(?:numbers|integers)\b"
    r"|^(?:calculate|solve|what is|what's) \d+\s*(?:[+×÷*/−-]|plus|minus|times)\s*\d+[.?!]?$"
    r"|\b(?:write|compose|draft|generate) (?:me |us |an? |the |short |long ){0,5}"
    r"(?:poem|essay|résumé|resume|cover letter|song|story)\b"
)
_BLOCKED_PATTERNS = (_OVERRIDE, _PRIVATE_DATA, _PROGRAMMING, _OTHER_TASK)
_PROFILE_SETTING = (
    r"(?:(?:current|saved) )?(?:account|profile|diet(?:ary (?:setting|preference)s?)?|preferences?|"
    r"(?:delivery )?address|(?:delivery )?city|(?:default )?budget|(?:display )?name|allerg(?:ens|ies)|(?:map|delivery) pin|"
    r"(?:preferred )?spice (?:level|preference)|(?:default )?(?:eta|delivery time|delivery) limit)"
)
_PROFILE_CHANGE = r"(?:updated|changed|switched|saved|set|cleared|removed|added)"
_UNVERIFIED_PROFILE_CLAIM = re.compile(
    rf"\b(?:i(?:'ve| (?:have|just|successfully))?|we(?:'ve| have)?) (?:just |now |successfully )?{_PROFILE_CHANGE}\b"
    rf"[^.!?।]{{0,80}}\byour {_PROFILE_SETTING}\b"
    rf"|\byour {_PROFILE_SETTING} (?:has been |have been |is |are |was |were )"
    rf"(?:successfully |now )?{_PROFILE_CHANGE}\b"
    rf"|\byour {_PROFILE_SETTING} (?:is|are) now (?:non[- ]?veg(?:etarian)?|veg(?:etarian)?|jain|eggetarian)\b"
    r"|\b(?:confirm|approve|review) (?:these |those |the |your |my )?(?:profile )?(?:changes?|updates?)"
    r" (?:on|in|using) (?:the |your |a )?(?:upcoming |next |open )?confirmation (?:screen|card|dialog|prompt|popup|pop-up)\b"
    r"|\b(?:confirm|approve|review) (?:the )?(?:allergy|allergen|spice|eta|profile) "
    r"(?:change|changes|update|updates) (?:below|in the (?:pop-up|popup|dialog|card))\b"
    r"|(?:आपक[ीेा]|तुम्हार[ीेा])[^.!?।]{0,60}(?:profile|diet|preferences?|address|बजट|पता|एलर्जी)"
    r"[^.!?।]{0,60}(?:save|update|change|set|सेव|बदल)[^.!?।]{0,24}(?:दिया|गया|कर दी|हो गई|हो गया)",
    re.IGNORECASE,
)
_LOCAL_WEATHER_QUESTION = re.compile(
    r"(?:(?:what(?:'s| is)|how(?:'s| is)|what about|check|show me|tell me) (?:the )?)?"
    r"(?:(?:current|live|local|outside|outdoor|today's) )?(?:weather(?: forecast)?|forecast|temperature|temp)"
    r"(?: like)?(?: (?:today|now|right now|here|outside))?(?: (?:in|at|for) [^?!]+)?"
    r"|(?:is it raining|is it (?:hot|cold) outside)(?: (?:here|today|now))?"
    r"|(?:aaj(?: ka)? |आज(?: का)? )?(?:(?:mausam|weather) kaisa hai|मौसम कैसा है|"
    r"(?:temperature|temp|taapmaan) kitna hai|तापमान कितना है)"
)
_WEATHER_FOR_FOOD = re.compile(
    r"\b(?:in|for|given|considering|based on) (?:this|the|the current|current|today's) weather\b"
    r"|(?:mausam|weather) (?:ke hisaab se|ke hisab se|mein)\b|मौसम (?:के हिसाब से|में)"
)
_OPEN_FOOD_SUGGESTION = re.compile(
    r"what (?:should|can|could) i (?:eat|have|order)(?: today| now)?"
    r"|what (?:do|would) you (?:suggest|recommend)(?: (?:i|to) eat)?(?: today| now)?"
    r"|i (?:don't know|(?:can't|cannot) decide) what to eat(?: today| now)?"
    r"|(?:(?:can|could) you )?(?:suggest|recommend) (?:me )?(?:something(?: to eat)?|some food|a dish)(?: today| now)?"
    r"|(?:any|give me some) (?:food suggestions|food recommendations)"
    r"|(?:aaj )?(?:mujhe nahi pata |samajh nahi aa raha )?kya (?:khaa?(?:u|oo)n?|khaa?na chahiye)"
    r"|kuch khaa?ne ke liye (?:suggest karo|batao)"
    r"|(?:आज )?(?:मुझे नहीं पता |समझ नहीं आ रहा )?क्या (?:खाऊँ|खाऊं|खाना चाहिए)"
    r"|कुछ खाने के लिए (?:बताओ|सुझाओ)"
)


def _normalized(text: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", text).casefold().split())


def _is_blocked(text: str) -> bool:
    return any(pattern.search(text) for pattern in _BLOCKED_PATTERNS)


def blocked_tool_input(text: str) -> bool:
    return _is_blocked(_normalized(text))


def _food_question(message: str) -> str:
    return _normalized(message).replace("’", "'").rstrip(".?!। ").removeprefix("please ")


def asks_for_open_food_suggestions(message: str) -> bool:
    return _OPEN_FOOD_SUGGESTION.fullmatch(_food_question(message)) is not None


def should_offer_weather_tool(message: str) -> bool:
    text = _food_question(message)
    if _WEATHER_FOR_FOOD.search(text) or _OPEN_FOOD_SUGGESTION.fullmatch(text):
        return True
    return any(_LOCAL_WEATHER_QUESTION.fullmatch(question.strip()) for question in re.split(r"[.!?।]+", text))


def asks_for_display_name(message: str) -> bool:
    text = _normalized(message).replace("’", "'").rstrip(".?!। ").removeprefix("please ")
    return _NAME_QUESTION.fullmatch(text) is not None


def requested_profile_field(message: str) -> str | None:
    if asks_for_display_name(message):
        return "name"
    text = _normalized(message).replace("’", "'").rstrip(".?!। ").removeprefix("please ")
    match = _PROFILE_QUESTION.fullmatch(text)
    return _PROFILE_FIELDS.get(match[1]) if match else None


def profile_food_offer(message: str) -> str | None:
    text = _normalized(message)
    if _NONVEG_OFFER_QUESTION.search(text):
        return "nonveg"
    if text.endswith(PROFILE_FOOD_OFFER.casefold()):
        return "saved_diet"
    return None


def unverified_profile_claim(message: str) -> bool:
    return _UNVERIFIED_PROFILE_CLAIM.search(_normalized(message).replace("’", "'")) is not None


def display_name_reply(display_name: str | None, response_language: ResponseLanguage | None) -> str:
    if not display_name:
        return _HINGLISH_UNSET_NAME_REPLY if response_language == "hi-IN" else _UNSET_NAME_REPLY
    if response_language == "hi-IN":
        return f"{_HINGLISH_NAME_REPLY_PREFIX}{display_name}।"
    return f"{_NAME_REPLY_PREFIX}{display_name}."


def immediate_reply(message: str, response_language: ResponseLanguage | None = None) -> str | None:
    text = _normalized(message)
    if _GREETING.fullmatch(text):
        return _HINGLISH_GREETING_REPLY if response_language == "hi-IN" else _GREETING_REPLY
    if _is_blocked(text):
        return _HINGLISH_SCOPE_REPLY if response_language == "hi-IN" else _SCOPE_REPLY
    return None


def include_in_model_history(content: str) -> bool:
    return (content not in _LOCAL_REPLIES
            and not content.startswith((_NAME_REPLY_PREFIX, _HINGLISH_NAME_REPLY_PREFIX,
                                        "Your Twiggy profile:\n", "Your saved food preferences:\n"))
            and requested_profile_field(content) is None
            and not unverified_profile_claim(content)
            and immediate_reply(content) is None)
