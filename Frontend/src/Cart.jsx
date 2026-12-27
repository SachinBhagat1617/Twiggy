import { useState } from 'react';
import { CartEtaLimit } from './CartEtaLimit.jsx';
import { Icon } from './Icon.jsx';
import './shopping.css';

const currency = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', maximumFractionDigits: 2,
});

function rupees(value) {
  return value != null && Number.isFinite(Number(value)) ? currency.format(Number(value)) : '—';
}

function SummaryLine({ label, icon, children }) {
  return (
    <div>
      <dt>{icon && <Icon name={icon} size={15} />}{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}

export function Cart({ value, status, actionError, onAction, busy, hasPreview }) {
  const items = Array.isArray(value?.items) ? value.items : [];
  const count = items.reduce((total, item) => total + (Number(item.quantity) || 0), 0);
  const [clearRevision, setClearRevision] = useState(null);
  const reviewingClear = clearRevision != null && clearRevision === value?.revision;
  const edit = (dishId, quantity) => onAction(quantity === 0
    ? { action: 'remove', dishId }
    : { action: 'set_quantity', dishId, quantity });
  const etaEditor = value && (
    <CartEtaLimit compact value={value.constraints?.maxEtaMinutes} busy={busy}
      onSave={(maxEtaMinutes) => onAction({ action: 'set_eta_limit', maxEtaMinutes })} />
  );

  return (
    <aside className="cart cart-interactive" aria-labelledby="cart-title">
      <div className="panel-heading cart-heading">
        <div className="cart-heading-title">
          <span className="shopping-symbol"><Icon name="bag" size={21} /></span>
          <h2 id="cart-title" tabIndex={-1}>Your cart</h2>
        </div>
        <span className="cart-count">{count} {count === 1 ? 'item' : 'items'}</span>
      </div>
      <a className="button button-link mobile-cart-back" href="#chat-input">Back to chat</a>
      <div className="cart-content" aria-live="polite" aria-busy={busy}>
        {actionError && <p className="form-error cart-action-error" role="alert">{actionError}</p>}
        {items.length ? (
          <>
            {value.restaurantName && <p className="cart-restaurant"><Icon name="mapPin" size={16} />{value.restaurantName}</p>}
            <ul className="cart-items">
              {items.map((item) => {
                const name = item.name || item.dishId || 'Dish';
                return <li className="cart-line" key={item.dishId}>
                  <div className="cart-line-main">
                    <span className="cart-line-name">{name}</span>
                    <strong className="cart-line-price">{rupees(item.total)}</strong>
                  </div>
                  <div className="cart-line-actions">
                    <div className="cart-quantity" role="group" aria-label={`Quantity of ${name}`}>
                      <button className="button button-outline" type="button" disabled={busy || item.quantity <= 1}
                        aria-label={`Decrease ${name} quantity`} onClick={() => edit(item.dishId, item.quantity - 1)}>
                        <Icon name="minus" size={16} />
                      </button>
                      <span aria-label={`${item.quantity} portions`}>{item.quantity}</span>
                      <button className="button button-outline" type="button" disabled={busy || item.quantity >= 2147483647}
                        aria-label={`Increase ${name} quantity`} onClick={() => edit(item.dishId, item.quantity + 1)}>
                        <Icon name="plus" size={16} />
                      </button>
                    </div>
                    <button className="button button-link cart-remove" type="button" disabled={busy}
                      aria-label={`Remove ${name}`} onClick={() => edit(item.dishId, 0)}>
                      <Icon name="trash" size={15} />Remove
                    </button>
                  </div>
                </li>;
              })}
            </ul>
            <dl className="cart-summary">
              <SummaryLine label="Total">{rupees(value.total)}</SummaryLine>
              {value.etaMinutes != null && <SummaryLine label="Delivery estimate" icon="clock">{value.etaMinutes} min</SummaryLine>}
              {value.constraints?.budgetCap != null && (
                <SummaryLine label="Cart budget" icon="shield">{rupees(value.constraints.budgetCap)}</SummaryLine>
              )}
            </dl>
            {etaEditor}
            {value.pricingAvailable === false && <p className="cart-wait">Pricing is currently unavailable.</p>}
            {reviewingClear ? (
              <div className="cart-clear" role="region" aria-label="Confirm clear cart">
                <p>Remove every dish from this cart?</p>
                <div className="cart-footer">
                  <button className="button button-outline" type="button" onClick={() => setClearRevision(null)}>Keep dishes</button>
                  <button className="button button-primary" type="button" disabled={busy} onClick={() => {
                    setClearRevision(null);
                    onAction({ action: 'clear', revision: clearRevision });
                  }}><Icon name="trash" size={16} />Clear cart</button>
                </div>
              </div>
            ) : (
              <div className="cart-footer cart-checkout">
                <button className="button button-primary" type="button" disabled={busy || hasPreview}
                  onClick={() => onAction({ action: 'preview' })}>
                  <Icon name="receipt" size={17} />{hasPreview ? 'Order preview in chat' : 'Preview order'}
                  {!hasPreview && <Icon name="arrowRight" size={16} />}
                </button>
                <button className="button button-link" type="button" disabled={busy}
                  onClick={() => setClearRevision(value.revision)}><Icon name="trash" size={15} />Clear cart</button>
              </div>
            )}
          </>
        ) : (
          <>
            <div className="cart-empty">
              <span className="shopping-symbol"><Icon name="bag" size={24} /></span>
              <p className="cart-message">{status || 'Your cart is empty.'}</p>
              {!status && <p>Choose a dish in chat to get started.</p>}
            </div>
            {etaEditor}
          </>
        )}
      </div>
    </aside>
  );
}
