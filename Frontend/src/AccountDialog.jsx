import { useEffect, useRef, useState } from 'react';
import { loadSignupOptions, login, signup } from './api.js';
import { DeliveryFields, deliveryDetails } from './DeliveryFields.jsx';
import { FoodPreferenceFields } from './FoodPreferenceFields.jsx';

function signupDetails(data, credentials) {
  const { addressText, lat, lng } = deliveryDetails(data);
  const displayName = data.get('displayName').trim();
  return {
    ...credentials,
    profile: {
      city: data.get('city').trim(),
      budget: Number(data.get('budget')),
      diet: data.get('diet'),
      allergens: data.getAll('allergens'),
      ...(displayName ? { displayName } : {}),
      ...(addressText ? { addressText } : {}),
      ...(lat != null ? { lat, lng } : {}),
    },
  };
}

export function AccountDialog({ message = '', initialCreating = false, onClose, onLogin }) {
  const [creating, setCreating] = useState(initialCreating);
  const [error, setError] = useState(message);
  const [busy, setBusy] = useState(false);
  const [options, setOptions] = useState(null);
  const [optionsError, setOptionsError] = useState(false);
  const [optionsAttempt, setOptionsAttempt] = useState(0);
  const [city, setCity] = useState('');
  const dialog = useRef(null);
  const errorMessage = useRef(null);
  const pending = useRef(false);

  useEffect(() => {
    const modal = dialog.current;
    modal.showModal();
    return () => modal.close();
  }, []);

  useEffect(() => {
    if (error) errorMessage.current?.focus();
  }, [error]);

  useEffect(() => {
    if (!creating || options) return;
    const controller = new AbortController();
    async function load() {
      try {
        const choices = await loadSignupOptions(controller.signal);
        if (!Array.isArray(choices?.cities) || !Array.isArray(choices?.allergens)) {
          throw new Error('Signup choices are unavailable.');
        }
        if (!controller.signal.aborted) setOptions(choices);
      } catch {
        if (!controller.signal.aborted) setOptionsError(true);
      }
    }
    void load();
    return () => controller.abort();
  }, [creating, options, optionsAttempt]);

  function retryOptions() {
    setOptions(null);
    setOptionsError(false);
    setOptionsAttempt((attempt) => attempt + 1);
  }

  async function handleSubmit(event) {
    event.preventDefault();
    if (pending.current || (creating && !options?.cities.length)) return;
    pending.current = true;
    setBusy(true);
    setError('');

    const form = event.currentTarget;
    const data = new FormData(form);
    const credentials = { email: data.get('email').trim(), password: data.get('password') };
    try {
      if (creating) {
        await signup(signupDetails(data, credentials));
        setCreating(false);
      }
      onLogin(await login(credentials));
    } catch (failed) {
      setError(failed.message);
    } finally {
      form.elements.password.value = '';
      pending.current = false;
      setBusy(false);
    }
  }

  return (
    <dialog id="account-dialog" ref={dialog} aria-labelledby="account-title" onCancel={(event) => {
      event.preventDefault();
      if (!pending.current) onClose();
    }}>
      <div className="dialog-heading">
        <h2 id="account-title">{creating ? 'Create a Twiggy account' : 'Sign in to Twiggy'}</h2>
        <button className="close-dialog" type="button" aria-label="Close" disabled={busy} onClick={onClose}>×</button>
      </div>
      <form className="account-form" onSubmit={handleSubmit}>
        {creating && (
          <label>Display name <span className="field-note">Optional. This is how Genie addresses you.</span>
            <input name="displayName" autoComplete="nickname" maxLength={80} />
          </label>
        )}
        <label>Email <input type="email" name="email" autoComplete="email" maxLength={254} required /></label>
        <label>Password
          <input type="password" name="password" autoComplete={creating ? 'new-password' : 'current-password'}
            minLength={creating ? 8 : undefined} aria-describedby={creating ? 'signup-password-note' : undefined} required />
          {creating && <span id="signup-password-note" className="field-note">Use at least 8 characters, up to 72 bytes.</span>}
        </label>
        {creating && <FoodPreferenceFields options={options} status={optionsError ? 'Could not load the signup choices.' : ''} onRetry={retryOptions}
          city={city} onCityChange={setCity} />}
        {creating && <DeliveryFields city={city} />}
        {error && <p className="form-error" role="alert" tabIndex={-1} ref={errorMessage}>{error}</p>}
        <div className="account-actions">
          <button className="button button-primary" type="submit" disabled={busy || (creating && !options?.cities.length)}>
            {busy ? (creating ? 'Creating account…' : 'Signing in…') : (creating ? 'Create account' : 'Sign in')}
          </button>
          <button className="button button-link" type="button" disabled={busy} onClick={() => {
            setCreating(!creating);
            setError('');
            setOptionsError(false);
          }}>
            {creating ? 'Sign in instead' : 'Create an account'}
          </button>
        </div>
      </form>
    </dialog>
  );
}

