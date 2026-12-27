import { useEffect, useRef, useState } from 'react';
import { forgetPreference, loadPreferences } from './api.js';
import { CartEtaLimit } from './CartEtaLimit.jsx';
import { ProfileSettings } from './ProfileSettings.jsx';

const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' });

function displayDate(value) {
  const date = new Date(value);
  return value && Number.isFinite(date.getTime()) ? dateFormat.format(date) : '';
}

export function PreferencesDialog({
  token, onClose, onUnauthorized, onProfileSaved, onForgotten, cart, cartStatus, cartBusy, etaError, onCartEtaChange,
}) {
  const [summaries, setSummaries] = useState(null);
  const [error, setError] = useState('');
  const [confirming, setConfirming] = useState(null);
  const [forgetting, setForgetting] = useState(false);
  const dialog = useRef(null);
  const keepButton = useRef(null);
  const pendingDelete = useRef(null);

  useEffect(() => {
    const modal = dialog.current;
    modal.showModal();
    return () => modal.close();
  }, []);

  useEffect(() => {
    if (confirming) keepButton.current?.focus();
  }, [confirming]);

  useEffect(() => {
    const request = new AbortController();
    async function refresh() {
      try {
        const result = await loadPreferences(token, request.signal);
        if (request.signal.aborted) return;
        if (!Array.isArray(result)) throw new Error('Twiggy returned an unexpected preferences response.');
        setSummaries(result);
      } catch (failed) {
        if (request.signal.aborted) return;
        if (failed.status === 401) onUnauthorized();
        else setError(failed.message);
      }
    }
    void refresh();
    return () => {
      request.abort();
      pendingDelete.current?.abort();
    };
  }, [token, onUnauthorized]);

  async function forget(id) {
    if (pendingDelete.current) return;
    const request = new AbortController();
    pendingDelete.current = request;
    setForgetting(true);
    setError('');
    try {
      await forgetPreference(token, id, request.signal);
      if (request.signal.aborted) return;
      setSummaries((previous) => previous.filter((summary) => summary.conversationId !== id));
      setConfirming(null);
      onForgotten(id);
    } catch (failed) {
      if (request.signal.aborted) return;
      if (failed.status === 401) onUnauthorized();
      else setError(failed.message);
    } finally {
      if (pendingDelete.current === request) pendingDelete.current = null;
      if (!request.signal.aborted) setForgetting(false);
    }
  }

  return (
    <dialog ref={dialog} aria-labelledby="preferences-title" onCancel={(event) => {
      event.preventDefault();
      onClose();
    }}>
      <div className="dialog-heading">
        <h2 id="preferences-title">Preferences</h2>
        <button className="close-dialog" type="button" aria-label="Close preferences" onClick={onClose}>×</button>
      </div>
      <ProfileSettings token={token} onUnauthorized={onUnauthorized} onSaved={onProfileSaved} />
      {cart ? (
        <CartEtaLimit value={cart.constraints?.maxEtaMinutes} busy={cartBusy} error={etaError}
          onSave={onCartEtaChange} />
      ) : (
        <section className="cart-eta-limit" aria-labelledby="cart-eta-preference-title">
          <h3 id="cart-eta-preference-title">Cart delivery time limit</h3>
          <p className="cart-eta-current" role="status">{cartStatus || 'Loading your cart…'}</p>
        </section>
      )}
      <h3 className="preference-section-title">Saved food preferences</h3>
      {error && <p className="form-error" role="alert">{error}</p>}
      {summaries === null && !error && <p className="cart-message" role="status">Loading your preferences…</p>}
      {summaries?.length === 0 && <p className="cart-message" role="status">Genie has no saved preferences yet.</p>}
      {summaries?.length > 0 && (
        <ul className="saved-preferences">
          {summaries.map(({ conversationId: id, summaryText, preferenceHints, updatedAt }) => (
            <li key={id} className="saved-preference">
              <p id={`preference-summary-${id}`}>{summaryText}</p>
              {preferenceHints?.length > 0 && (
                <ul className="preference-hints" aria-label="Preference details">
                  {preferenceHints.map(({ kind, value, source }, index) => (
                    <li key={`${kind}-${source}-${index}`}><span>{kind}</span> {value}</li>
                  ))}
                </ul>
              )}
              <div className="preference-actions">
                {displayDate(updatedAt) && <time dateTime={updatedAt}>{displayDate(updatedAt)}</time>}
                {confirming === id ? (
                  <div className="account-actions" aria-label="Confirm preference removal">
                    <button className="button button-outline" type="button" ref={keepButton} disabled={forgetting}
                      onClick={() => setConfirming(null)}>Keep</button>
                    <button className="button button-primary" type="button" disabled={forgetting}
                      onClick={() => void forget(id)}>Confirm forget</button>
                  </div>
                ) : (
                  <button className="button button-link" type="button" disabled={forgetting}
                    aria-describedby={`preference-summary-${id}`} onClick={() => {
                      setError('');
                      setConfirming(id);
                    }}>Forget</button>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}
    </dialog>
  );
}
