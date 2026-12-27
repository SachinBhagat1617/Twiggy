import { useCallback, useEffect, useId, useRef, useState } from 'react';
import { advanceDemoOrder, cancelOwnedOrder, loadOrders, trackOwnedOrder } from './api.js';
import { Icon } from './Icon.jsx';
import './orders.css';

const steps = [
  ['PLACED', 'Placed', 'receipt'],
  ['ACCEPTED', 'Accepted', 'check'],
  ['PREPARING', 'Preparing', 'chef'],
  ['OUT_FOR_DELIVERY', 'On the way', 'scooter'],
  ['DELIVERED', 'Delivered', 'package'],
];
const terminal = new Set(['CANCELLED', 'DELIVERED']);
const cancellable = new Set(['PLACED', 'ACCEPTED', 'PREPARING']);
const statusLabels = new Map([...steps, ['CANCELLED', 'Cancelled']]);
const stepIndex = new Map(steps.map(([status], index) => [status, index]));
const statusMessages = {
  PLACED: 'Your order is waiting for the restaurant to accept it.',
  ACCEPTED: 'The restaurant has accepted your order.',
  PREPARING: 'The kitchen is preparing your dishes.',
  OUT_FOR_DELIVERY: 'Your dishes are on the way to you.',
  DELIVERED: 'Your order has been delivered.',
  CANCELLED: 'This order was cancelled.',
};
const currency = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
const timestamp = new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short' });
const observationTime = new Intl.DateTimeFormat('en-IN', { timeStyle: 'short' });

function placedAt(value) {
  return Number.isFinite(Date.parse(value)) ? timestamp.format(new Date(value)) : '';
}

export function OrderProgress({
  initial, token, onUnauthorized, onUpdate, live = true, compact = false,
  onRequestCancellation, cancellationRequestPending = false,
}) {
  const heading = useId();
  const [order, setOrder] = useState(initial);
  const [observedUpdates, setObservedUpdates] = useState([]);
  const [trackingError, setTrackingError] = useState('');
  const [retry, setRetry] = useState(0);
  const [confirmCancel, setConfirmCancel] = useState(false);
  const [cancelError, setCancelError] = useState('');
  const [cancelling, setCancelling] = useState(false);
  const [advanceError, setAdvanceError] = useState('');
  const [advancing, setAdvancing] = useState(false);
  const pendingCancel = useRef(null);
  const pendingAdvance = useRef(null);
  const latestOrder = useRef(initial);
  const isFinished = terminal.has(order.status);
  const orderDate = placedAt(order.placedAt);
  const currentStep = stepIndex.get(order.status) ?? -1;
  const nextStep = currentStep >= 0 ? steps[currentStep + 1] : null;
  const canAdvance = live && token && order.demoAdvanceAvailable === true && nextStep;
  const canCancel = cancellable.has(order.status) && (!compact || onRequestCancellation);

  const receive = useCallback((update) => {
    const previous = latestOrder.current;
    if (update?.orderId !== initial.orderId || terminal.has(previous.status)) return;
    if (update.status !== 'CANCELLED' && (
      !stepIndex.has(update.status) || stepIndex.get(update.status) < stepIndex.get(previous.status)
    )) return;
    if (update.status !== previous.status) {
      const observedAt = new Date();
      setObservedUpdates((previousUpdates) => [
        { status: update.status, observedAt }, ...previousUpdates,
      ]);
    }
    latestOrder.current = update;
    setOrder(update);
    onUpdate?.(update);
  }, [initial.orderId, onUpdate]);

  useEffect(() => {
    if (compact && initial !== latestOrder.current) receive(initial);
  }, [compact, initial, receive]);

  useEffect(() => {
    if (!live || !token || isFinished) return;
    const controller = new AbortController();
    let reconnect;

    async function track() {
      setTrackingError('');
      try {
        await trackOwnedOrder(token, initial.orderId, controller.signal, (event) => {
          if (event.type === 'order') receive(event.order);
          if (event.type === 'error') {
            throw Object.assign(new Error(event.message || 'Live updates are unavailable.'), { status: event.status });
          }
        });
        if (!controller.signal.aborted && !terminal.has(latestOrder.current.status)) {
          reconnect = window.setTimeout(track, 1000);
        }
      } catch (failure) {
        if (controller.signal.aborted) return;
        if (failure.status === 401) onUnauthorized();
        else setTrackingError(failure.message);
      }
    }

    void track();
    return () => {
      controller.abort();
      window.clearTimeout(reconnect);
    };
  }, [initial.orderId, isFinished, live, onUnauthorized, receive, retry, token]);

  useEffect(() => () => {
    pendingCancel.current?.abort();
    pendingAdvance.current?.abort();
  }, []);

  async function cancel() {
    if (pendingCancel.current || pendingAdvance.current) return;
    const request = new AbortController();
    pendingCancel.current = request;
    setCancelling(true);
    setCancelError('');
    try {
      const updated = await cancelOwnedOrder(token, order.orderId, request.signal);
      if (!request.signal.aborted) {
        receive(updated);
        setConfirmCancel(false);
      }
    } catch (error) {
      if (request.signal.aborted) return;
      if (error.status === 401) onUnauthorized();
      else setCancelError(error.message);
    } finally {
      pendingCancel.current = null;
      if (!request.signal.aborted) setCancelling(false);
    }
  }

  async function advance() {
    if (!canAdvance || pendingAdvance.current || pendingCancel.current || latestOrder.current.status !== order.status) return;
    const request = new AbortController();
    pendingAdvance.current = request;
    setAdvancing(true);
    setAdvanceError('');
    try {
      const updated = await advanceDemoOrder(token, order.orderId, order.status, request.signal);
      if (!request.signal.aborted) receive(updated);
    } catch (error) {
      if (request.signal.aborted) return;
      if (error.status === 401) {
        onUnauthorized();
      } else if (error.status === 409) {
        setAdvanceError('The order status changed. Check the current step before advancing again.');
        setRetry((value) => value + 1);
      } else {
        setAdvanceError('Could not advance this demo order. Check the current status and try again.');
      }
    } finally {
      pendingAdvance.current = null;
      if (!request.signal.aborted) setAdvancing(false);
    }
  }

  return (
    <section className="order-progress" aria-labelledby={heading} data-order-status={order.status}>
      <header className="order-progress-heading">
        <div className="order-heading-main">
          <span className="order-emblem"><Icon name="bag" size={21} /></span>
          <div className="order-heading-copy">
            <h2 id={heading}>{order.restaurantName}</h2>
            <p>{order.groupCartId ? 'Group order' : 'Order'}{orderDate && (
              <> · <time dateTime={order.placedAt}>{orderDate}</time></>
            )}</p>
          </div>
        </div>
        <div className="order-heading-status">
          {live && token && !isFinished && !trackingError && <span className="order-live-label">Live tracking</span>}
          <strong className="order-status" role="status">{statusLabels.get(order.status) ?? order.status}</strong>
        </div>
      </header>
      {currentStep >= 0 && (
        <ol className="order-timeline" aria-label="Delivery progress">
          {steps.map(([status, label, icon], index) => (
            <li key={status} aria-current={index === currentStep ? 'step' : undefined}
              className={index < currentStep ? 'order-step-complete' : undefined}>
              <span className="order-step-icon"><Icon name={icon} size={18} /></span>
              <span>{label}</span>
            </li>
          ))}
        </ol>
      )}
      <div className="order-status-detail">
        <p>{statusMessages[order.status]}</p>
        {!isFinished && order.delivery?.remainingEtaMinutes != null && (
          <span className="order-eta"><Icon name="clock" size={15} />{order.delivery.remainingEtaMinutes} min left</span>
        )}
      </div>
      <details className="order-receipt" open={compact ? undefined : true}>
        <summary>
          <span><Icon name="receipt" size={16} />Order details</span>
          <strong>{Number.isFinite(order.total) ? currency.format(order.total) : 'Total unavailable'}</strong>
          <Icon name="chevronDown" size={16} />
        </summary>
        <div className="order-receipt-body">
          {order.items?.length > 0 && (
            <ul className="order-lines" aria-label="Ordered items">
              {order.items.map((item) => <li key={item.dishId}>
                <span>{item.quantity} × {item.name || item.dishId}</span>
                {item.total != null && <span>{currency.format(item.total)}</span>}
              </li>)}
            </ul>
          )}
          {!compact && order.delivery?.city && (
            <p className="order-address"><Icon name="mapPin" size={15} />{order.delivery.addressText || order.delivery.city}</p>
          )}
          <p className="order-id">Order ID <code>{order.orderId}</code></p>
        </div>
      </details>
      {observedUpdates.length > 0 && (
        <details className="order-observations">
          <summary><Icon name="clock" size={16} />Updates in this session<Icon name="chevronDown" size={16} /></summary>
          <ol aria-label="Observed delivery updates">
            {observedUpdates.map(({ status, observedAt }) => (
              <li key={status}><strong>{statusLabels.get(status)}</strong>
                <time dateTime={observedAt.toISOString()}>{observationTime.format(observedAt)}</time></li>
            ))}
          </ol>
        </details>
      )}
      {trackingError && (
        <div className="order-actions">
          <p className="form-error" role="alert">{trackingError}</p>
          <button className="button button-outline" type="button" onClick={() => setRetry((value) => value + 1)}>
            Retry tracking
          </button>
        </div>
      )}
      {(canAdvance || (!isFinished && advanceError)) && (
        <div className="order-demo-control">
          {canAdvance && (
            <button className="button button-outline" type="button" disabled={advancing || cancelling}
              onClick={() => void advance()}>{advancing ? 'Advancing…' : `Demo: advance to ${nextStep[1]}`}</button>
          )}
          {advanceError && <p className="form-error" role="alert">{advanceError}</p>}
        </div>
      )}
      {canCancel && (
        !compact && confirmCancel ? (
          <div className="order-cancel">
            <p>Cancel this order?</p>
            <div className="order-actions">
              <button className="button button-outline" type="button" disabled={cancelling}
                onClick={() => { setConfirmCancel(false); setCancelError(''); }}>Keep order</button>
              <button className="button button-primary" type="button" disabled={cancelling || advancing}
                onClick={() => void cancel()}>{cancelling ? 'Cancelling…' : 'Confirm cancellation'}</button>
            </div>
            {cancelError && <p className="form-error" role="alert">{cancelError}</p>}
          </div>
        ) : (
          <button className="button button-link order-cancel-link" type="button" disabled={advancing || cancellationRequestPending}
            onClick={() => {
              if (compact) onRequestCancellation(order.orderId);
              else setConfirmCancel(true);
            }}><Icon name="x" size={16} />Cancel order</button>
        )
      )}
    </section>
  );
}

export function Orders({ token, onUnauthorized, onSignIn, onChat }) {
  const [orders, setOrders] = useState(null);
  const [selected, setSelected] = useState(null);
  const [page, setPage] = useState(0);
  const [reload, setReload] = useState(0);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!token) return;
    const request = new AbortController();
    setOrders(null);
    setError('');
    loadOrders(token, page, request.signal).then((data) => {
      if (request.signal.aborted) return;
      if (!Array.isArray(data)) throw new Error('Twiggy returned an unexpected order history.');
      setOrders(data);
      setSelected(data[0]?.orderId ?? null);
    }).catch((failure) => {
      if (request.signal.aborted) return;
      if (failure.status === 401) onUnauthorized();
      else setError(failure.message);
    });
    return () => request.abort();
  }, [token, page, reload, onUnauthorized]);

  const update = useCallback((order) => {
    setOrders((previous) => previous?.map((entry) => entry.orderId === order.orderId ? order : entry));
  }, []);
  const current = orders?.find((order) => order.orderId === selected);

  return (
    <main className="workspace order-page">
      <section className="order-list-panel" aria-labelledby="order-history-heading">
        <h1 id="order-history-heading"><span className="order-emblem"><Icon name="receipt" size={20} /></span>Orders</h1>
        {!token ? (
          <>
            <p>Sign in to view and track your orders.</p>
            <button className="button button-primary" type="button" onClick={onSignIn}>Sign in</button>
          </>
        ) : error ? (
          <>
            <p className="form-error" role="alert">{error}</p>
            <button className="button button-outline" type="button" onClick={() => setReload((value) => value + 1)}>Retry</button>
          </>
        ) : orders === null ? <p role="status">Loading your orders…</p> : (
          <>
            {orders.length ? (
              <ul className="order-list">
                {orders.map((order) => (
                  <li key={order.orderId}>
                    <button type="button" aria-pressed={selected === order.orderId}
                      onClick={() => setSelected(order.orderId)}>
                      <strong>{order.restaurantName}</strong>
                      <span>{statusLabels.get(order.status)} · {currency.format(order.total)}</span>
                      <small>{placedAt(order.placedAt)}</small>
                    </button>
                  </li>
                ))}
              </ul>
            ) : (
              <>
                <p>{page ? 'There are no more orders.' : 'You haven’t placed an order yet.'}</p>
                {!page && <button className="button button-primary" type="button" onClick={onChat}>Chat with Genie</button>}
              </>
            )}
            {(page > 0 || orders.length === 20) && (
              <div className="order-actions">
                <button className="button button-outline" type="button" disabled={page === 0}
                  onClick={() => setPage(page - 1)}>Newer</button>
                <button className="button button-outline" type="button" disabled={orders.length < 20}
                  onClick={() => setPage(page + 1)}>Older</button>
              </div>
            )}
          </>
        )}
      </section>
      {current && (
        <OrderProgress key={current.orderId} initial={current} token={token} onUnauthorized={onUnauthorized} onUpdate={update} />
      )}
    </main>
  );
}
