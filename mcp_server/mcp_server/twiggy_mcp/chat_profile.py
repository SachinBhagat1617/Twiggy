import re
import unicodedata
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from typing import Annotated, Any, Literal
from uuid import UUID, uuid4

import jwt
from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, StrictInt, StringConstraints, TypeAdapter, ValidationError, model_validator
from pydantic.alias_generators import to_camel

from .catalogue import allergen_codes
from .commerce import Commerce, CommerceError
from .delivery_pin import PIN_HELP, DeliveryPinRequest, DeliveryPoint, delivery_pin_request
from .guardrails import PROFILE_FOOD_OFFER, PROFILE_NONVEG_OFFER, display_name_reply
from .memory import PreferenceHint, PreferenceMemory, explicit_preference, is_durable_food_preference
from .models import AllergenCodes, Diet, PositiveEtaMinutes, ResponseLanguage, Rupees


_ISSUER = "twiggy-genie"
_AUDIENCE = "genie-profile-update"
_DIET_NAMES = {"veg": "Vegetarian", "jain": "Jain", "eggetarian": "Eggetarian", "nonveg": "Non-vegetarian"}
_DIET_ALIASES = {
    "veg": "veg", "vegetarian": "veg", "jain": "jain", "eggetarian": "eggetarian", "eggitarian": "eggetarian",
    "nonveg": "nonveg", "non veg": "nonveg", "non-veg": "nonveg", "non vegetarian": "nonveg",
    "non-vegetarian": "nonveg",
}
_EDIT_TARGET = r" (?:(?:my|the) )?(?:saved |default |current |preferred )?"
_EDIT = r"(?:set(?: up)?|change|update|switch|save|edit|adjust)" + _EDIT_TARGET
_DIET_COMMAND = re.compile(
    r"(?:(?:set|c?hange|update|switch|save|edit)" + _EDIT_TARGET
    + r"(?:diet|(?:food |dietary )?(?:preferences?|choice)) (?:to|as)|switch me to) (.+)"
)
_DIET_STATEMENT = re.compile(
    r"(?:(?:save|remember) (?:that )?)?i(?:'m| am) (?:a )?(veg(?:etarian)?|jain|eggetarian|non[- ]?veg(?:etarian)?)"
)
_REFERENCED_DIET = re.compile(r"(?:set|c?hange|switch|update) it to (.+)")
_BUDGET_ADJUSTMENT = r"(?:decrease|increase|lower|raise|reduce)"
_BUDGET_COMMAND = re.compile(
    rf"(?:(?:{_EDIT}|{_BUDGET_ADJUSTMENT}{_EDIT_TARGET})budget|"
    rf"(?:my |the )?(?:default )?budget (?:{_BUDGET_ADJUSTMENT}|set|change|update)) to (.+)"
)
_AMOUNT = re.compile(r"(?:₹\s*|(?:rs\.?|inr)\s+)?(\d{1,10}(?:\.\d{1,2})?)(?:\s*(k|thousand))?(?: rupees)?")
_ALLERGEN_FIELDS = r"(?:allergens?|allergies|allergy(?: list)?|allergen list)"
_ALLERGEN_ADD = re.compile(rf"add (.+) to (?:my |the )?(?:saved )?{_ALLERGEN_FIELDS}")
_ALLERGEN_REMOVE = re.compile(rf"remove (.+) from (?:my |the )?(?:saved )?{_ALLERGEN_FIELDS}")
_ALLERGEN_BY_FIELD = re.compile(rf"(?:in )?(?:(?:my|the) )?{_ALLERGEN_FIELDS} (add|remove) (.+)")
_ALLERGEN_SET = re.compile(_EDIT + _ALLERGEN_FIELDS + r" (?:to|as) (.+)")
_ALLERGEN_ENTRY = re.compile(rf"(?:add|save|record|register|set up) (?:(?:an?|my) )?(.+?) {_ALLERGEN_FIELDS}")
_ALLERGEN_FOR = re.compile(rf"(?:add|save|record|register|set up) (?:(?:an?|my) )?{_ALLERGEN_FIELDS} (?:(?:for|to|as) )?(.+)")
_ALLERGEN_INCLUDE = re.compile(_EDIT + _ALLERGEN_FIELDS + r" to (?:include|add) (.+)")
_ALLERGEN_CLEAR = re.compile(r"(?:clear|remove) (?:all )?(?:my |the )?(?:saved )?(?:allergens|allergies|allergy list|allergen list)")
_ALLERGEN_INCOMPLETE = re.compile(
    rf"(?:add|save|record|register|setup|set up|set|change|update|remove) (?:(?:an?|my|the) )?(?:saved )?{_ALLERGEN_FIELDS}"
)
_NAME_COMMAND = re.compile(_EDIT + r"(?:display |profile )?name to (.+)", re.IGNORECASE)
_CITY_COMMAND = re.compile(_EDIT + r"(?:delivery )?city to (.+)", re.IGNORECASE)
_ADDRESS_COMMAND = re.compile(_EDIT + r"(?:delivery )?address to (.+)", re.IGNORECASE)
_ADDRESS_STATEMENT = re.compile(r"(?:delivery )?address(?:\s*:\s*|\s+)(.+)", re.IGNORECASE)
_ADDRESS_PIN = re.compile(r"\s+with (?:a )?(?:map )?pin\s+", re.IGNORECASE)
_CLEAR_CONTACT = re.compile(r"(?:clear|remove) (?:my |the )?(display name|name|delivery address|address|delivery pin|map pin)")
_ALLERGY_STATEMENT = re.compile(
    r"(?:(?:save|remember) (?:that )?)?i(?:(?:'m| am) allergic to| (?:have|have got) (?:an? )?allergy to) (.+)"
)
_ALLERGY_NOUN = re.compile(r"(?:(?:save|remember) (?:that )?)?i (?:have|have got) (?:an? )?(.+) allergy")
_ONE_OFF_ALLERGY = re.compile(
    r"[.!?;]|\b(?:today|tonight|this time|right now|for this order)\b"
    r"|(?:,\s*|\s+(?:and|then)\s+)(?:please\s+)?(?:order|find|show|add)\b"
)
_SPICE_FIELD = r"(?:spice(?: level| preference)?|spiciness(?: level| preference)?)"
_ETA_FIELD = r"(?:(?:default |saved |preferred )?(?:(?:max(?:imum)? )?(?:delivery (?:time|eta)|eta)(?: limit| preference)?|delivery limit))"
_SPICE_COMMAND = re.compile(
    rf"(?:(?:{_EDIT}|make{_EDIT_TARGET}){_SPICE_FIELD} (?:to |as |at )?|(?:my )?{_SPICE_FIELD} (?:to|as|at) )(.+)"
)
_SPICE_STATEMENT = re.compile(rf"(?:my )?(?:preferred )?{_SPICE_FIELD} (?:should be|should stay) (.+)")
_SPICE_PREFERENCE = re.compile(r"i (?:usually )?prefer (?:my (?:food|meals) )?(.+?)(?: food| dishes| meals)?")
_ETA_COMMAND = re.compile(
    rf"(?:(?:{_EDIT}|(?:make|{_BUDGET_ADJUSTMENT}){_EDIT_TARGET})(?:(?:a|an) )?{_ETA_FIELD} (?:to |as |at |of )?"
    rf"|(?:my )?{_ETA_FIELD} (?:to|as|at) )(.+)"
)
_SPICE_CLEAR = re.compile(rf"(?:clear|remove|reset){_EDIT_TARGET}{_SPICE_FIELD}")
_ETA_CLEAR = re.compile(rf"(?:clear|remove|reset){_EDIT_TARGET}{_ETA_FIELD}")
_SETTING_INCOMPLETE = (
    (re.compile(rf"{_EDIT}{_SPICE_FIELD}"), "preferred_spice_level"),
    (re.compile(rf"{_EDIT}{_ETA_FIELD}"), "default_max_eta_minutes"),
)
_SPICE_LABELS = {0: "No spice", 1: "Very mild", 2: "Mild", 3: "Medium", 4: "Spicy", 5: "Very spicy"}
_SPICE_ALIASES = {
    **{label.casefold(): level for level, label in _SPICE_LABELS.items()},
    "no heat": 0, "not spicy": 0, "light": 2, "less spicy": 2, "moderate": 3, "hot": 4,
    "extra spicy": 5, "very hot": 5, "extra hot": 5,
}
_SPICE_VALUE = re.compile(r"(?:level )?([0-5])(?:\s*(?:/|out of)\s*5)?")
_ETA_VALUE = re.compile(r"([0-9]{1,10})(?:\s*(?:minutes?|mins?|m))?")
_PREFERENCE_VALUE_PROMPTS = {
    "preferred_spice_level": "What spice level should I save? Choose 0 to 5, or say ‘no preference’.",
    "default_max_eta_minutes": "What default delivery limit should I save, in minutes? You can also say ‘no limit’.",
    "add_allergens": "Which allergens should I add to your profile? For example, ‘peanuts’.",
}
_CLAUSE_BREAK = re.compile(
    r"(?:\s*[,;]\s*(?:and\s+)?|\s+(?:and(?: then)?|then|also)\s+)"
    rf"(?=(?:please )?(?:(?:set|c?hange|update|switch|save|edit|adjust|add|remove|clear|reset|make|record|register|order|find|show|"
    rf"decrease|increase|lower|raise|reduce)\s+|(?:my |the )?(?:default )?budget\s+|"
    rf"(?:my )?(?:{_SPICE_FIELD}|{_ETA_FIELD}) (?:to|as|at)\s+|"
    rf"(?:in )?(?:my |the )?{_ALLERGEN_FIELDS}\s+(?:add|remove)\s+))",
    re.IGNORECASE,
)

Revision = Annotated[StrictInt, Field(ge=0)]
DisplayName = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=80, pattern=r"^[^\x00-\x1f\x7f-\x9f]+$")]
AddressText = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)]
CityName = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=120)]
Latitude = Annotated[float, Field(ge=-90, le=90, allow_inf_nan=False)]
Longitude = Annotated[float, Field(ge=-180, le=180, allow_inf_nan=False)]
PreferredSpiceLevel = Annotated[StrictInt, Field(ge=0, le=5)]


class PendingProfileConfirmation(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    expiresAt: AwareDatetime
    proof: Annotated[str, StringConstraints(min_length=1, max_length=8192)]
    summary: Annotated[str, StringConstraints(min_length=1, max_length=4000)]
    deliveryPoint: DeliveryPoint | None = None


class PolicyPatch(BaseModel):
    model_config = ConfigDict(extra="forbid")

    diet: Diet | None = None
    budget: Rupees | None = None
    allergens: AllergenCodes | None = None
    display_name: DisplayName | None = None
    address_text: AddressText | None = None
    city: CityName | None = None
    lat: Latitude | None = None
    lng: Longitude | None = None
    preferred_spice_level: PreferredSpiceLevel | None = None
    default_max_eta_minutes: PositiveEtaMinutes | None = None

    @model_validator(mode="after")
    def validate_fields(self) -> "PolicyPatch":
        for key in ("diet", "budget", "allergens", "city"):
            if key in self.model_fields_set and getattr(self, key) is None:
                raise ValueError(f"Omit {key} to keep its current value")
        if (("lat" in self.model_fields_set) != ("lng" in self.model_fields_set)
                or (self.lat is None) != (self.lng is None)):
            raise ValueError("Provide both latitude and longitude or clear both")
        return self

    def commerce_body(self) -> dict[str, Any]:
        return {to_camel(key): value for key, value in self.model_dump(mode="json", exclude_unset=True).items()}


class FoodPreferenceUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    kind: Literal["like", "dislike", "usual"]
    value: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=160)]


class ProfileChanges(PolicyPatch):
    add_allergens: AllergenCodes | None = None
    remove_allergens: AllergenCodes | None = None
    food_preference: FoodPreferenceUpdate | None = None


class PolicyChange(BaseModel):
    kind: Literal["policy"] = "policy"
    revision: Revision
    patch: PolicyPatch
    added_allergens: AllergenCodes = Field(default_factory=list)


class PreferenceChange(BaseModel):
    kind: Literal["preference"] = "preference"
    revision: Revision
    conversation_id: UUID
    hint: PreferenceHint


class DeliveryPinChange(BaseModel):
    kind: Literal["delivery_pin"] = "delivery_pin"
    revision: Revision
    point: DeliveryPoint


_CHANGE = TypeAdapter(Annotated[PolicyChange | PreferenceChange | DeliveryPinChange, Field(discriminator="kind")])


@dataclass(frozen=True)
class PolicyIntent:
    field: Literal[
        "diet", "budget", "add_allergens", "remove_allergens", "allergens", "display_name", "city", "address_text",
        "clear_pin", "preferred_spice_level", "default_max_eta_minutes",
    ]
    value: str


@dataclass(frozen=True)
class PolicyIntents:
    edits: tuple[PolicyIntent, ...]
    needs_clarification: bool = False


def profile_change_intent(
    message: str, *, after_profile_read: bool = False, referenced_field: str | None = None,
    previous_reply: str | None = None,
) -> PolicyIntents | PreferenceHint | None:
    original = " ".join(unicodedata.normalize("NFKC", message).split())
    original = re.sub(r"^(?:(?:can|could|would) you (?:please )?|please )", "", original, flags=re.IGNORECASE)
    parts = _CLAUSE_BREAK.split(original)
    if len(parts) == 1:
        edit = _policy_intent(original, allow_diet_reference=after_profile_read)
        if edit is None:
            edit = _profile_value_followup(original, referenced_field, previous_reply)
        return PolicyIntents((edit,)) if edit else explicit_preference(message)

    direct = [_policy_intent(part) for part in parts]
    if after_profile_read or any(direct):
        direct = [edit or _policy_intent(part, allow_diet_reference=True) for part, edit in zip(parts, direct)]
    edits = tuple(edit for edit in direct if edit is not None)
    if not edits:
        return None
    needs_clarification = len(edits) != len(parts)
    if needs_clarification and (statement := _ALLERGY_STATEMENT.fullmatch(original.casefold().replace("’", "'"))):
        if _ONE_OFF_ALLERGY.search(statement[1]):
            return None
    return PolicyIntents(edits, needs_clarification)


def _policy_intent(original: str, *, allow_diet_reference: bool = False) -> PolicyIntent | None:
    original = re.sub(r"^please ", "", original, flags=re.IGNORECASE)
    for pattern, field in ((_NAME_COMMAND, "display_name"), (_CITY_COMMAND, "city"),
                           (_ADDRESS_COMMAND, "address_text"), (_ADDRESS_STATEMENT, "address_text")):
        if match := pattern.fullmatch(original):
            return PolicyIntent(field, match[1])

    text = original.casefold().replace("’", "'").rstrip(".?!। ").removesuffix(" please")
    if match := _CLEAR_CONTACT.fullmatch(text):
        field = {"name": "display_name", "display name": "display_name", "address": "address_text",
                 "delivery address": "address_text", "delivery pin": "clear_pin", "map pin": "clear_pin"}[match[1]]
        return PolicyIntent(field, "")
    if match := _DIET_COMMAND.fullmatch(text):
        return PolicyIntent("diet", match[1].removesuffix(" please"))
    if allow_diet_reference and (match := _REFERENCED_DIET.fullmatch(text)):
        value = match[1].removesuffix(" please")
        if value in _DIET_ALIASES:
            return PolicyIntent("diet", value)
    if match := _DIET_STATEMENT.fullmatch(text):
        return PolicyIntent("diet", match[1])
    if match := _BUDGET_COMMAND.fullmatch(text):
        return PolicyIntent("budget", match[1])
    if _SPICE_CLEAR.fullmatch(text):
        return PolicyIntent("preferred_spice_level", "no preference")
    if _ETA_CLEAR.fullmatch(text):
        return PolicyIntent("default_max_eta_minutes", "no limit")
    for pattern, field in _SETTING_INCOMPLETE:
        if pattern.fullmatch(text):
            return PolicyIntent(field, "")
    if match := _SPICE_COMMAND.fullmatch(text) or _SPICE_STATEMENT.fullmatch(text):
        return PolicyIntent("preferred_spice_level", match[1])
    if (match := _SPICE_PREFERENCE.fullmatch(text)) and match[1] in _SPICE_ALIASES:
        return PolicyIntent("preferred_spice_level", match[1])
    if match := _ETA_COMMAND.fullmatch(text):
        return PolicyIntent("default_max_eta_minutes", match[1])
    if _ALLERGEN_CLEAR.fullmatch(text):
        return PolicyIntent("allergens", "none")
    if _ALLERGEN_INCOMPLETE.fullmatch(text):
        return PolicyIntent("add_allergens", "")
    if match := _ALLERGEN_ADD.fullmatch(text) or _ALLERGEN_INCLUDE.fullmatch(text) or _ALLERGEN_ENTRY.fullmatch(text):
        return PolicyIntent("add_allergens", match[1])
    if (match := _ALLERGY_STATEMENT.fullmatch(text) or _ALLERGY_NOUN.fullmatch(text)) and not _ONE_OFF_ALLERGY.search(match[1]):
        return PolicyIntent("add_allergens", match[1])
    if match := _ALLERGEN_REMOVE.fullmatch(text):
        return PolicyIntent("remove_allergens", match[1])
    if match := _ALLERGEN_BY_FIELD.fullmatch(text):
        return PolicyIntent("add_allergens" if match[1] == "add" else "remove_allergens", match[2])
    if match := _ALLERGEN_SET.fullmatch(text):
        return PolicyIntent("allergens", match[1])
    if match := _ALLERGEN_FOR.fullmatch(text):
        return PolicyIntent("add_allergens", match[1])
    return None


def _profile_value_followup(message: str, referenced_field: str | None, previous_reply: str | None) -> PolicyIntent | None:
    value = message.casefold().rstrip(".?!। ").removesuffix(" please")
    reference = _REFERENCED_DIET.fullmatch(value)
    if reference:
        value = reference[1]
    if (_PREFERENCE_VALUE_PROMPTS["preferred_spice_level"] == previous_reply
            or (referenced_field == "preferred_spice_level" and reference)):
        if value in _SPICE_ALIASES or value in {"no preference", "none"} or _SPICE_VALUE.fullmatch(value):
            return PolicyIntent("preferred_spice_level", value)
    if (_PREFERENCE_VALUE_PROMPTS["default_max_eta_minutes"] == previous_reply
            or (referenced_field == "default_max_eta_minutes" and reference)):
        if value in {"no limit", "unlimited", "none"} or _ETA_VALUE.fullmatch(value):
            return PolicyIntent("default_max_eta_minutes", value)
    if _PREFERENCE_VALUE_PROMPTS["add_allergens"] == previous_reply:
        if match := re.fullmatch(r"(?:add |to )?([\w][\w ,_-]{0,79})", value):
            return PolicyIntent("add_allergens", match[1])
    return None


class ProfileChangeError(ValueError):
    pass


class ChatProfile:
    def __init__(self, commerce: Commerce, memory: PreferenceMemory, signing_key: bytes):
        self.commerce = commerce
        self.memory = memory
        self.signing_key = signing_key

    async def read(self, token: str, field: str, language: ResponseLanguage | None) -> str:
        if field == "preferences":
            hints = await self.memory.list_hints(token)
            if not hints:
                return "You have no saved food preferences yet. You can tell me what you like or avoid."
            return "Your saved food preferences:\n" + "\n".join(f"• {label}" for label in hints)

        profile = await self.commerce.profile(token)
        name = profile.get("displayName")
        name = name.strip() if isinstance(name, str) else ""
        if field == "name":
            return display_name_reply(name, language)
        if field == "address":
            address = profile.get("addressText") or "No delivery address saved."
            return f"Your Twiggy profile:\nDelivery address: {address}"

        if field == "diet_preferences":
            diet = _DIET_NAMES.get(profile.get("diet"), "None saved")
            allergens = ", ".join(profile.get("allergens", [])) or "None saved"
            budget = Decimal(str(profile["budget"]))
            offer = PROFILE_NONVEG_OFFER if profile.get("diet") == "nonveg" else PROFILE_FOOD_OFFER
            return (
                f"Your Twiggy profile:\nDiet: {diet}\nAllergens to avoid: {allergens}\nDefault budget: ₹{budget:,.2f}"
                f"\nPreferred spice level: {_spice_label(profile.get('preferredSpiceLevel'))}"
                f"\nDefault delivery limit: {_eta_label(profile.get('defaultMaxEtaMinutes'))}\n\n{offer}"
            )

        fields = {
            "diet": ("Diet", _DIET_NAMES.get(profile.get("diet"), "None saved")),
            "budget": ("Default budget", f"₹{Decimal(str(profile['budget'])):,.2f}"),
            "allergens": ("Allergens to avoid", ", ".join(profile.get("allergens", [])) or "None saved"),
            "city": ("City", profile.get("city") or "None saved"),
            "preferred_spice_level": ("Preferred spice level", _spice_label(profile.get("preferredSpiceLevel"))),
            "default_max_eta_minutes": ("Default delivery limit", _eta_label(profile.get("defaultMaxEtaMinutes"))),
        }
        if field == "profile":
            return "Your Twiggy profile:\n" + "\n".join([
                f"Display name: {name or 'None saved'}", *(f"{label}: {value}" for label, value in fields.values()),
            ])
        label, value = fields[field]
        detail = f"Your Twiggy profile:\n{label}: {value}"
        if field == "default_max_eta_minutes":
            detail += "\nSay ‘What is my cart ETA limit?’ to check the current cart."
        return detail

    async def propose(
        self, token: str, subject: str, conversation_id: UUID | None,
        intent: PolicyIntents | PreferenceHint | DeliveryPinRequest,
    ) -> dict[str, Any] | None:
        if isinstance(intent, DeliveryPinRequest):
            point = intent.point
            if point is None:
                hint = "Open the short map link and copy the pin’s coordinates. " if intent.short_link else ""
                raise ProfileChangeError(hint + PIN_HELP)
            profile = await self.commerce.profile(token)
            if point.lat == profile.get("lat") and point.lng == profile.get("lng"):
                return None
            change = DeliveryPinChange(revision=_profile_revision(profile), point=point)
            summary = f"Save delivery pin {point.lat:.6f}, {point.lng:.6f} for {profile['city']}."
            if profile.get("addressText"):
                summary += f" Saved address: {profile['addressText']}."
        elif isinstance(intent, PreferenceHint):
            return await self._propose_preference(token, subject, conversation_id, intent)
        else:
            if intent.needs_clarification:
                raise ProfileChangeError("I couldn’t identify every requested change. Tell me which profile settings to update and their new values.")
            try:
                changes = _combined_profile_changes(intent.edits)
            except ValidationError as exc:
                raise ProfileChangeError("That update contains an invalid value. Check the spelling, length, or range and try again.") from exc
            return await self.propose_changes(token, subject, changes)
        return self._confirmation(subject, change, summary, point)

    async def propose_changes(
        self, token: str, subject: str, changes: ProfileChanges, conversation_id: UUID | None = None,
    ) -> dict[str, Any] | None:
        if changes.food_preference is not None:
            if changes.model_fields_set - {"food_preference"}:
                raise ProfileChangeError("Review a saved food preference separately from account and address changes.")
            value = changes.food_preference.value
            if not is_durable_food_preference(value):
                raise ProfileChangeError("Enter a lasting food preference, such as ‘I usually order idli’.")
            hint = PreferenceHint(kind=changes.food_preference.kind, value=value, source="EXPLICIT")
            return await self._propose_preference(token, subject, conversation_id, hint)

        proposed = await self._policy_change(token, changes)
        if proposed is None:
            return None
        change, summary = proposed
        point = (DeliveryPoint(lat=change.patch.lat, lng=change.patch.lng)
                 if change.patch.lat is not None and change.patch.lng is not None else None)
        return self._confirmation(subject, change, summary, point)

    async def _propose_preference(
        self, token: str, subject: str, conversation_id: UUID | None, hint: PreferenceHint,
    ) -> dict[str, Any] | None:
        conversation_id = conversation_id or uuid4()
        current = await self.memory.find_summary(token, conversation_id)
        if current and hint in current.preference_hints:
            return None
        change = PreferenceChange(revision=current.revision if current else 0, conversation_id=conversation_id, hint=hint)
        return self._confirmation(subject, change, f"Save food preference: {hint.kind} — {hint.value}.")

    def _confirmation(
        self, subject: str, change: PolicyChange | PreferenceChange | DeliveryPinChange,
        summary: str, point: DeliveryPoint | None = None,
    ) -> dict[str, Any]:
        identifier = str(uuid4())
        expiry = datetime.now(UTC) + timedelta(minutes=5)
        proof = jwt.encode({
            "iss": _ISSUER, "aud": _AUDIENCE, "sub": subject, "jti": identifier, "exp": expiry,
            "change": {"kind": change.kind, **change.model_dump(mode="json", exclude_unset=True)},
        }, self.signing_key, algorithm="HS256")
        proposal: dict[str, Any] = {"id": identifier, "expiresAt": expiry.isoformat(), "proof": proof, "summary": summary}
        if point is not None:
            proposal["deliveryPoint"] = point.model_dump()
        return proposal

    async def apply(
        self, token: str, subject: str, pending: PendingProfileConfirmation,
    ) -> Literal["policy", "preference", "delivery_pin"]:
        return await self.apply_proof(token, subject, pending.id, pending.proof)

    async def apply_proof(
        self, token: str, subject: str, confirmation_id: UUID, proof: str,
    ) -> Literal["policy", "preference", "delivery_pin"]:
        try:
            claims = jwt.decode(
                proof, self.signing_key, algorithms=["HS256"], issuer=_ISSUER, audience=_AUDIENCE,
                options={"require": ["iss", "aud", "sub", "jti", "exp", "change"]},
            )
            if claims["sub"] != subject or claims["jti"] != str(confirmation_id):
                raise jwt.InvalidTokenError("Profile confirmation belongs to a different session")
            change = _CHANGE.validate_python(claims["change"])
        except (jwt.InvalidTokenError, ValidationError) as exc:
            raise ProfileChangeError("That profile preview is invalid or expired. Ask me to propose the change again.") from exc

        if isinstance(change, PreferenceChange):
            await self.memory.save_hint(token, change.conversation_id, change.hint, change.revision)
            return change.kind
        if isinstance(change, DeliveryPinChange):
            patch = change.point.model_dump()
        else:
            if change.added_allergens:
                await self._require_catalogue_allergens(set(change.added_allergens))
            patch = change.patch.commerce_body()
        await self.commerce.request(token, "PATCH", "/api/profile", body={
            **patch, "expectedProfileRevision": change.revision,
        })
        return change.kind

    async def _policy_change(self, token: str, changes: ProfileChanges) -> tuple[PolicyChange, str] | None:
        profile = await self.commerce.profile(token)
        revision = _profile_revision(profile)
        patch: dict[str, Any] = {}
        summary = []

        if changes.diet is not None and changes.diet != profile.get("diet"):
            patch["diet"] = changes.diet
            summary.append(f"Set saved diet to {_DIET_NAMES[changes.diet]}.")
        if changes.budget is not None and changes.budget != Decimal(str(profile["budget"])):
            patch["budget"] = changes.budget
            summary.append(f"Set default budget to ₹{changes.budget:,.2f}.")
        if "preferred_spice_level" in changes.model_fields_set and changes.preferred_spice_level != profile.get("preferredSpiceLevel"):
            patch["preferred_spice_level"] = changes.preferred_spice_level
            summary.append("Clear your preferred spice level." if changes.preferred_spice_level is None
                           else f"Set preferred spice level to {_spice_label(changes.preferred_spice_level)}.")
        if "default_max_eta_minutes" in changes.model_fields_set and changes.default_max_eta_minutes != profile.get("defaultMaxEtaMinutes"):
            patch["default_max_eta_minutes"] = changes.default_max_eta_minutes
            summary.append("Clear your default delivery limit." if changes.default_max_eta_minutes is None
                           else f"Set default delivery limit to {_eta_label(changes.default_max_eta_minutes)}.")
        if "display_name" in changes.model_fields_set and changes.display_name != profile.get("displayName"):
            patch["display_name"] = changes.display_name
            summary.append(f"Set display name to {changes.display_name}." if changes.display_name else "Clear display name.")
        if "address_text" in changes.model_fields_set and changes.address_text != profile.get("addressText"):
            patch["address_text"] = changes.address_text
            summary.append(f"Set delivery address to {changes.address_text}." if changes.address_text else "Clear delivery address.")
        if changes.city is not None:
            city = await self._delivery_city(changes.city)
            if city != profile.get("city"):
                patch["city"] = city
                summary.append(f"Set delivery city to {city}.")

        if "lat" in changes.model_fields_set:
            lat, lng = (round(changes.lat, 6), round(changes.lng, 6)) if changes.lat is not None else (None, None)
            if (lat, lng) != (profile.get("lat"), profile.get("lng")) or "address_text" in patch or "city" in patch:
                patch.update(lat=lat, lng=lng)
                summary.append(f"Set delivery pin to {lat:.6f}, {lng:.6f}." if lat is not None else "Clear the delivery pin.")
        elif ("address_text" in patch or "city" in patch) and profile.get("lat") is not None:
            summary.append("Changing the delivery address or city clears the previous pin.")

        current = set(profile.get("allergens", []))
        updated = _updated_allergens(current, changes)
        added = updated - current
        if added:
            await self._require_catalogue_allergens(added)
        if updated != current:
            patch["allergens"] = sorted(updated)
            final_list = ", ".join(sorted(updated)) or "None"
            summary.append(f"Allergens to avoid after saving: {final_list}.")
        if not patch:
            return None
        return PolicyChange(revision=revision, patch=PolicyPatch(**patch), added_allergens=sorted(added)), " ".join(summary)

    async def _delivery_city(self, value: str) -> str:
        options = await self.commerce.request(None, "GET", "/api/signup/options")
        cities = options.get("cities") if isinstance(options, dict) else None
        if not isinstance(cities, list) or any(not isinstance(city, str) for city in cities):
            raise ProfileChangeError("I couldn't check Twiggy’s delivery cities. Please try again.")
        requested = "bengaluru" if value.casefold() in {"bangalore", "banglore"} else value.casefold()
        city = next((city for city in cities if city.casefold() == requested), None)
        if city is None:
            raise ProfileChangeError(f"Choose a delivery city Twiggy serves. Available cities include {', '.join(cities[:8])}.")
        return city

    async def _require_catalogue_allergens(self, requested: set[str]) -> None:
        options = await self.commerce.request(None, "GET", "/api/signup/options")
        available = options.get("allergens") if isinstance(options, dict) else None
        if not isinstance(available, list) or any(not isinstance(code, str) for code in available):
            raise ProfileChangeError("I couldn't check the available allergens. Please try again.")
        if not requested <= set(available):
            codes = ", ".join(sorted(set(available))[:8])
            if codes:
                raise ProfileChangeError(f"That allergen isn't in Twiggy’s catalogue. Available options include {codes}.")
            raise ProfileChangeError("That allergen isn't in Twiggy’s catalogue. Use an allergen from the current menu catalogue.")


def _spice_label(level: int | None) -> str:
    return f"{_SPICE_LABELS[level]} ({level}/5)" if level in _SPICE_LABELS else "No preference"


def _eta_label(minutes: int | None) -> str:
    return "No limit" if minutes is None else f"{minutes} {'minute' if minutes == 1 else 'minutes'}"


def _chat_profile_changes(intent: PolicyIntent) -> ProfileChanges:
    if not intent.value and intent.field in _PREFERENCE_VALUE_PROMPTS:
        raise ProfileChangeError(_PREFERENCE_VALUE_PROMPTS[intent.field])
    if intent.field == "diet":
        diet = _DIET_ALIASES.get(intent.value)
        if diet is None:
            raise ProfileChangeError("Choose Vegetarian, Jain, Eggetarian, or Non-vegetarian for your saved diet.")
        return ProfileChanges(diet=diet)
    if intent.field == "budget":
        amount = _AMOUNT.fullmatch(intent.value.replace(",", ""))
        if amount is None:
            raise ProfileChangeError("Enter a budget in rupees, such as ‘set my budget to ₹500’.")
        return ProfileChanges(budget=Decimal(amount[1]) * (1000 if amount[2] else 1))
    if intent.field == "preferred_spice_level":
        if intent.value in {"no preference", "none", "any"}:
            return ProfileChanges(preferred_spice_level=None)
        if intent.value in _SPICE_ALIASES:
            return ProfileChanges(preferred_spice_level=_SPICE_ALIASES[intent.value])
        if amount := _SPICE_VALUE.fullmatch(intent.value):
            return ProfileChanges(preferred_spice_level=int(amount[1]))
        raise ProfileChangeError(_PREFERENCE_VALUE_PROMPTS[intent.field])
    if intent.field == "default_max_eta_minutes":
        if intent.value in {"no limit", "unlimited", "none"}:
            return ProfileChanges(default_max_eta_minutes=None)
        if (amount := _ETA_VALUE.fullmatch(intent.value)) and 1 <= int(amount[1]) <= 2_147_483_647:
            return ProfileChanges(default_max_eta_minutes=int(amount[1]))
        raise ProfileChangeError(_PREFERENCE_VALUE_PROMPTS[intent.field])
    if intent.field == "display_name":
        return ProfileChanges(display_name=intent.value or None)
    if intent.field == "city":
        return ProfileChanges(city=intent.value)
    if intent.field == "clear_pin":
        return ProfileChanges(lat=None, lng=None)
    if intent.field == "address_text":
        parts = _ADDRESS_PIN.split(intent.value, maxsplit=1)
        pin = delivery_pin_request(f"delivery pin {parts[1]}") if len(parts) == 2 else delivery_pin_request(intent.value)
        values: dict[str, Any] = {"address_text": parts[0] or None} if len(parts) == 2 or pin is None else {}
        if pin:
            if pin.point is None:
                raise ProfileChangeError(PIN_HELP)
            values.update(pin.point.model_dump())
        return ProfileChanges(**values)

    names = [] if intent.field == "allergens" and intent.value in {"none", "no allergens"} else re.split(
        r"\s*,\s*|\s+and\s+", intent.value,
    )
    if len(names) > 20 or any(not name or len(name) > 32 for name in names):
        raise ProfileChangeError("Name the allergens you want to save, add, or remove from your profile.")
    return ProfileChanges(**{intent.field: sorted(allergen_codes(names))})


def _combined_profile_changes(edits: tuple[PolicyIntent, ...]) -> ProfileChanges:
    fields: dict[str, Any] = {}
    for edit in edits:
        for field, value in _chat_profile_changes(edit).model_dump(exclude_unset=True).items():
            if field in fields and fields[field] != value:
                if field not in {"add_allergens", "remove_allergens"}:
                    raise ProfileChangeError("Provide one final value for each profile setting in this update.")
                value = sorted(set(fields[field]) | set(value))
            fields[field] = value
    return ProfileChanges(**fields)


def _updated_allergens(current: set[str], changes: ProfileChanges) -> set[str]:
    added = allergen_codes(changes.add_allergens)
    removed = allergen_codes(changes.remove_allergens)
    if changes.allergens is not None:
        if added or removed:
            raise ProfileChangeError("Set the allergen list or ask to add and remove entries in a separate update.")
        return allergen_codes(changes.allergens)
    if added & removed:
        raise ProfileChangeError("Choose whether to add or remove each allergen.")
    if not removed <= current:
        raise ProfileChangeError("Those allergens aren't all on your profile. Ask me to list your saved allergens.")
    updated = (current | added) - removed
    if len(updated) > 100:
        raise ProfileChangeError("Your profile can hold up to 100 allergens.")
    return updated


def _profile_revision(profile: dict[str, Any]) -> int:
    revision = profile.get("profileRevision")
    if type(revision) is not int or revision < 0:
        raise ProfileChangeError("I couldn't check your current profile version. Try the update again later.")
    return revision
