import { useEffect, useId, useState } from 'react';
import { Icon } from './Icon.jsx';
import './checkout.css';

const rupees = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', minimumFractionDigits: 0, maximumFractionDigits: 2,
});

function validAmount(value) {
  return value != null && Number.isFinite(Number(value));
}

export function CheckoutConfirmation({ value, cart, replying, onReply }) {
  const heading = useId();
  const expiry = Date.parse(value.expiresAt);
  const isExpired = () => !Number.isFinite(expiry) || expiry <= Date.now();
  const [expired, setExpired] = useState(isExpired);
  const secondApproval = value.secondApproval === true;
  const overBudget = value.overBudget === true;
  const needsSecondApproval = !secondApproval && value.requiresReconfirmation === true;
  const hasTotal = validAmount(value.total);
  const items = Array.isArray(cart?.items) ? cart.items : [];
  const portions = items.reduce((total, item) => total + (Number(item.quantity) || 0), 0);
  const eta = cart?.etaMinutes;

  let title = 'Review your order';
  let approveLabel = 'Place order';
  if (secondApproval) {
    title = 'Confirm your order again';
  } else if (overBudget) {
    title = 'This order exceeds your saved budget';
    approveLabel = needsSecondApproval ? 'Continue over budget' : 'Place over-budget order';
  } else if (needsSecondApproval) {
    approveLabel = 'Continue to final approval';
  }

  useEffect(() => {
    const remaining = expiry - Date.now();
    if (!Number.isFinite(remaining) || remaining <= 0) return;
    const timeout = window.setTimeout(() => setExpired(true), remaining);
    return () => window.clearTimeout(timeout);
  }, [expiry]);

  function decide(answer) {
    if (!isExpired()) void onReply(answer);
  }

  return (
    <section className="checkout-review" aria-labelledby={heading}>
      <div className="checkout-heading">
        <div className="checkout-emblem"><Icon name="receipt" size={20} /></div>
        <div className="checkout-title">
          <h2 id={heading}>{title}</h2>
          {cart?.restaurantName && <p>{cart.restaurantName}</p>}
        </div>
        {hasTotal && <div className="checkout-total"><span>Total</span><strong>{rupees.format(value.total)}</strong></div>}
      </div>
      {(items.length > 0 || eta != null) && (
        <div className="checkout-details">
          {items.length > 0 && (
            <details className="checkout-items">
              <summary><Icon name="bag" size={16} />{portions} {portions === 1 ? 'item' : 'items'}<Icon name="chevronDown" size={15} /></summary>
              <ul aria-label="Order items">
                {items.map((item) => (
                  <li key={item.dishId}>
                    <span>{item.quantity} × {item.name || item.dishId}</span>
                    {validAmount(item.total) && <strong>{rupees.format(item.total)}</strong>}
                  </li>
                ))}
              </ul>
            </details>
          )}
          {eta != null && <span className="checkout-eta"><Icon name="clock" size={16} />Estimated delivery in {eta} min</span>}
        </div>
      )}
      <div className="checkout-footer">
        <div className="checkout-guidance" aria-live="polite">
          <Icon name={expired ? 'clock' : 'shield'} size={17} />
          <div>
            {expired ? <p>This preview expired. Ask Genie for a fresh preview.</p> : (
              <>
                {overBudget && hasTotal && validAmount(value.budget) && (
                  <p>Your saved budget is {rupees.format(value.budget)}.</p>
                )}
                <p>{needsSecondApproval ? 'Orders above ₹2,000 need a second approval.' : 'Your approval places this order.'}</p>
              </>
            )}
          </div>
        </div>
        <div className="checkout-actions">
          <button className="button button-outline" type="button" disabled={replying || expired} onClick={() => decide('no')}>
            Not now
          </button>
          <button className="button button-primary" type="button" disabled={replying || expired} onClick={() => decide('yes')}>
            {approveLabel}<Icon name="arrowRight" size={16} />
          </button>
        </div>
      </div>
    </section>
  );
}
