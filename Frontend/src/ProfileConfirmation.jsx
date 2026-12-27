import { useEffect, useState } from 'react';
import { formatDeliveryPoint } from './deliveryPoint.js';

export function ProfileConfirmation({ value, replying, onReply }) {
  const expiry = Date.parse(value.expiresAt);
  const [now, setNow] = useState(Date.now);
  const expired = !Number.isFinite(expiry) || expiry <= now;
  const point = formatDeliveryPoint(value.deliveryPoint?.lat, value.deliveryPoint?.lng);
  const title = point ? 'Review delivery point' : 'Review profile change';

  useEffect(() => {
    if (expired) return;
    const timer = window.setTimeout(() => setNow(Date.now()), expiry - Date.now());
    return () => window.clearTimeout(timer);
  }, [expiry, expired]);

  return (
    <section className="confirmation profile-confirmation" aria-label={title} aria-live="polite">
      <div>
        <strong>{title}</strong>
        <p>{expired ? 'This proposal expired. Ask Genie for the change again.' : value.summary}</p>
        {!expired && point && (
          <a className="delivery-map-link"
            href={`https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(point)}`}
            target="_blank" rel="noopener noreferrer">Review pin on map</a>
        )}
      </div>
      <div className="confirmation-actions">
        <button className="button button-outline" type="button" disabled={replying}
          onClick={() => void onReply('cancel profile update')}>Keep current profile</button>
        <button className="button button-primary" type="button" disabled={replying || expired}
          onClick={() => void onReply('confirm profile update')}>Save profile change</button>
      </div>
    </section>
  );
}
