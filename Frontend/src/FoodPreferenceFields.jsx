import { useRef, useState } from 'react';

export const DIET_LABELS = {
  veg: 'Vegetarian',
  jain: 'Jain',
  eggetarian: 'Eggetarian',
  nonveg: 'Non-vegetarian',
};

export function allergenLabel(code) {
  const words = code.replace(/[_-]+/g, ' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

export function FoodPreferenceFields({ options, status, onRetry, city, onCityChange, profile }) {
  const [selectedAllergens, setSelectedAllergens] = useState(profile?.allergens ?? []);
  const allergenSelect = useRef(null);
  const cities = options?.cities ?? [];
  const cityChoices = profile?.city && !cities.includes(profile.city) ? [profile.city, ...cities] : cities;
  const availableAllergens = (options?.allergens ?? []).filter((code) => !selectedAllergens.includes(code));

  return <fieldset>
    <legend>Food preferences</legend>
    {!options && !status && <p className="signup-options-status" role="status">Loading cities and allergens…</p>}
    {(status || (options && cities.length === 0)) && <div className="signup-options-status">
      <p className="form-error" role="alert">{status || 'No delivery cities are available right now.'}</p>
      <button className="button button-link" type="button" onClick={onRetry}>Retry</button>
    </div>}
    <div className="field-row">
      <label>City
        <select name="city" autoComplete="address-level2" value={city} onChange={(event) => onCityChange(event.target.value)}
          disabled={cities.length === 0} required>
          <option value="" disabled>Select a city</option>
          {cityChoices.map((value) => <option key={value} value={value}>{value}</option>)}
        </select>
      </label>
      <label>Default budget (₹)
        <input type="number" name="budget" min="0" step="0.01" defaultValue={profile?.budget ?? 500} required />
      </label>
    </div>
    <div className="field-row">
      <label>Diet
        <select name="diet" defaultValue={profile?.diet ?? 'veg'}>
          {Object.entries(DIET_LABELS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </label>
      <label>Allergens to avoid (optional)
        <select ref={allergenSelect} value="" disabled={availableAllergens.length === 0} onChange={(event) => {
          const code = event.target.value;
          setSelectedAllergens((selected) => selected.includes(code) ? selected : [...selected, code]);
        }}>
          <option value="" disabled>{options && !options.allergens.length ? 'No allergen options available' : 'Add an allergen'}</option>
          {availableAllergens.map((code) => <option key={code} value={code}>{allergenLabel(code)}</option>)}
        </select>
      </label>
    </div>
    <span className="sr-only" role="status">
      {selectedAllergens.length} {selectedAllergens.length === 1 ? 'allergen' : 'allergens'} selected
    </span>
    {selectedAllergens.length > 0 && <ul className="signup-allergen-chips" aria-label="Selected allergens">
      {selectedAllergens.map((code) => <li className="signup-allergen-chip" key={code}>
        <input type="hidden" name="allergens" value={code} />
        {allergenLabel(code)}
        <button type="button" className="signup-allergen-remove" aria-label={`Remove ${allergenLabel(code)}`}
          onClick={() => {
            setSelectedAllergens((selected) => selected.filter((item) => item !== code));
            requestAnimationFrame(() => allergenSelect.current?.focus());
          }}>×</button>
      </li>)}
    </ul>}
  </fieldset>;
}
