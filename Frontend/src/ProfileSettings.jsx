import { useEffect, useRef, useState } from 'react';
import { loadProfile, loadSignupOptions, updateProfile } from './api.js';
import { DeliveryFields, deliveryDetails } from './DeliveryFields.jsx';
import { DIET_LABELS, FoodPreferenceFields, allergenLabel } from './FoodPreferenceFields.jsx';

const currency = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });

function SavedFoodPreferences({ profile, optionsError, loading, retryOptions }) {
  return <fieldset>
    <legend>Food preferences</legend>
    {profile.city && <p className="field-note">City · {profile.city}</p>}
    {profile.diet && <p className="field-note">Diet · {DIET_LABELS[profile.diet]}</p>}
    {profile.budget != null && <p className="field-note">Default budget · {currency.format(profile.budget)}</p>}
    <p className="field-note">Allergens to avoid · {profile.allergens?.length ? profile.allergens.map(allergenLabel).join(', ') : 'None selected'}</p>
    <p className="field-note" role="status">{loading ? 'Loading city and allergen choices…' : 'City and allergen choices are unavailable.'}</p>
    {optionsError && <button type="button" className="button button-link" onClick={retryOptions}>Retry choices</button>}
  </fieldset>;
}

export function ProfileSettings({ token, onUnauthorized, onSaved }) {
  const [profile, setProfile] = useState(null);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [saving, setSaving] = useState(false);
  const [formVersion, setFormVersion] = useState(0);
  const [profileAttempt, setProfileAttempt] = useState(0);
  const [profileChanged, setProfileChanged] = useState(false);
  const [city, setCity] = useState('');
  const [options, setOptions] = useState(null);
  const [optionsError, setOptionsError] = useState(false);
  const [optionsAttempt, setOptionsAttempt] = useState(0);
  const saveRequest = useRef(null);

  useEffect(() => {
    const request = new AbortController();
    loadProfile(token, request.signal).then((data) => {
      if (request.signal.aborted) return;
      setProfile(data);
      setCity(data.city ?? '');
    }).catch((failure) => {
      if (request.signal.aborted) return;
      if (failure.status === 401) onUnauthorized();
      else setError(failure.message);
    });
    return () => {
      request.abort();
      saveRequest.current?.abort();
    };
  }, [token, onUnauthorized, profileAttempt]);

  useEffect(() => {
    const request = new AbortController();
    loadSignupOptions(request.signal).then((choices) => {
      if (request.signal.aborted) return;
      if (!Array.isArray(choices?.cities) || choices.cities.length === 0 || !Array.isArray(choices.allergens)) {
        throw new Error('Profile choices are unavailable.');
      }
      setOptions(choices);
    }).catch(() => {
      if (!request.signal.aborted) setOptionsError(true);
    });
    return () => request.abort();
  }, [optionsAttempt]);

  function refreshProfile() {
    setProfile(null);
    setProfileChanged(false);
    setError('');
    setProfileAttempt((attempt) => attempt + 1);
  }

  function retryOptions() {
    setOptionsError(false);
    setOptionsAttempt((attempt) => attempt + 1);
  }

  async function save(event) {
    event.preventDefault();
    if (saveRequest.current) return;
    const form = new FormData(event.currentTarget);
    const displayName = form.get('displayName').trim() || null;
    setError('');
    setNotice('');
    let details;
    try {
      details = deliveryDetails(form);
    } catch (failure) {
      setError(failure.message);
      return;
    }
    const changes = {};
    if (displayName !== profile.displayName) changes.displayName = displayName;
    const addressChanged = details.addressText !== profile.addressText;
    const cityChanged = form.has('city') && city !== profile.city;
    if (cityChanged) changes.city = city;
    if (form.has('diet')) {
      const diet = form.get('diet');
      const budget = Number(form.get('budget'));
      const allergens = form.getAll('allergens').sort();
      if (diet !== profile.diet) changes.diet = diet;
      if (budget !== profile.budget) changes.budget = budget;
      if (allergens.join('\n') !== [...profile.allergens].sort().join('\n')) changes.allergens = allergens;
    }
    if (addressChanged) changes.addressText = details.addressText;
    if (cityChanged || addressChanged || details.lat !== profile.lat || details.lng !== profile.lng) {
      changes.lat = details.lat;
      changes.lng = details.lng;
    }
    if (!Object.keys(changes).length) {
      setNotice('Your profile is up to date.');
      return;
    }
    if (Number.isSafeInteger(profile.profileRevision)) changes.expectedProfileRevision = profile.profileRevision;

    const request = new AbortController();
    saveRequest.current = request;
    setSaving(true);
    try {
      const updated = await updateProfile(token, changes, request.signal);
      if (!request.signal.aborted) {
        setProfile(updated);
        setCity(updated.city ?? '');
        setFormVersion((version) => version + 1);
        const saved = cityChanged ? 'City saved.' : 'Address saved.';
        setNotice((cityChanged || addressChanged) && updated.lat == null
          ? `${saved} Set a delivery point when you’re ready to check out.` : 'Profile saved.');
        onSaved();
      }
    } catch (failure) {
      if (request.signal.aborted) return;
      if (failure.status === 401) onUnauthorized();
      else if (failure.status === 409) {
        setProfileChanged(true);
        setError('Your profile changed since you opened it. Reload your profile before saving again.');
      } else setError(failure.message);
    } finally {
      saveRequest.current = null;
      if (!request.signal.aborted) setSaving(false);
    }
  }

  return (
    <section className="profile-settings" aria-labelledby="profile-section-title">
      <h3 id="profile-section-title" className="preference-section-title">Your profile</h3>
      {profile ? (
        <form key={formVersion} className="account-form" onSubmit={save}>
          <label>Display name <input name="displayName" autoComplete="nickname" maxLength={80}
            defaultValue={profile.displayName ?? ''} /></label>
          {options && profile.city && profile.diet && profile.budget != null ?
            <FoodPreferenceFields options={options} city={city} onCityChange={setCity} profile={profile} /> :
            <SavedFoodPreferences profile={profile} optionsError={optionsError} loading={!options && !optionsError} retryOptions={retryOptions} />}
          <DeliveryFields profile={profile} city={city} />
          <button className="button button-outline profile-save" type="submit" disabled={saving || profileChanged}>
            {saving ? 'Saving…' : 'Save profile'}
          </button>
        </form>
      ) : !error && <p className="field-note" role="status">Loading your profile…</p>}
      {error && <p className="form-error" role="alert">{error}</p>}
      {profileChanged && <button className="button button-outline" type="button" onClick={refreshProfile}>Reload profile</button>}
      {notice && <p className="field-note profile-notice" role="status">{notice}</p>}
    </section>
  );
}
