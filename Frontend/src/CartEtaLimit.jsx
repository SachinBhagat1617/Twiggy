import { useEffect, useId, useState } from 'react';
import { Icon } from './Icon.jsx';
import './cartEtaLimit.css';

const MAX_MINUTES = 2147483647;

export function CartEtaLimit({ value, onSave, busy, compact = false, error }) {
  const inputId = useId();
  const helpId = useId();
  const titleId = useId();
  const [draft, setDraft] = useState(value == null ? '' : String(value));
  const minutes = draft.trim() ? Number(draft) : null;
  const valid = minutes != null && Number.isInteger(minutes) && minutes >= 0 && minutes <= MAX_MINUTES;
  const current = value == null ? 'No limit set' : `${value} min`;

  useEffect(() => {
    setDraft(value == null ? '' : String(value));
  }, [value]);

  const editor = (
    <form className="cart-eta-form" onSubmit={(event) => {
      event.preventDefault();
      if (valid && minutes !== value && !busy) onSave(minutes);
    }}>
      <p id={helpId} className="field-note">Applies to this cart. The delivery estimate is shown separately.</p>
      <label htmlFor={inputId}>Maximum delivery time (minutes)</label>
      <input id={inputId} type="number" inputMode="numeric" min="0" max={MAX_MINUTES} step="1" required
        aria-describedby={helpId} placeholder="e.g. 45" value={draft} onChange={(event) => setDraft(event.target.value)}
        disabled={busy} />
      <div className="cart-eta-actions">
        <button className="button button-primary" type="submit" disabled={busy || !valid || minutes === value}>
          Save limit
        </button>
        {value != null && <button className="button button-outline" type="button" disabled={busy}
          onClick={() => onSave(null)}>Clear limit</button>}
      </div>
      {error && <p className="form-error" role="alert">{error}</p>}
    </form>
  );

  if (compact) {
    return (
      <details className="cart-eta-limit cart-eta-compact">
        <summary><Icon name="clock" size={16} /><span>Delivery time limit</span><strong>{current}</strong></summary>
        {editor}
      </details>
    );
  }

  return (
    <section className="cart-eta-limit" aria-labelledby={titleId}>
      <h3 id={titleId}>Cart delivery time limit</h3>
      <p className="cart-eta-current" role="status">{current}</p>
      {editor}
    </section>
  );
}
