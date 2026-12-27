import { useCallback, useEffect, useRef, useState } from 'react';
import { formatDeliveryPoint, parseDeliveryPoint } from './deliveryPoint.js';

const MAPS = 'https://www.google.com/maps';

function mapLink(point) {
  return `${MAPS}/search/?api=1&query=${encodeURIComponent(`${point.lat},${point.lng}`)}`;
}

export function deliveryDetails(data) {
  const lat = data.get('lat');
  const lng = data.get('lng');
  if (Boolean(lat) !== Boolean(lng)) throw new Error('Enter both latitude and longitude, or leave both blank.');
  const addressText = data.get('addressText').trim() || null;
  return { addressText, lat: lat ? Number(lat) : null, lng: lng ? Number(lng) : null };
}

export function DeliveryFields({ profile, city }) {
  const [point, setPoint] = useState(() => {
    const selected = parseDeliveryPoint(formatDeliveryPoint(profile?.lat, profile?.lng) ?? '');
    return selected ? { ...selected, city } : null;
  });
  const [devicePoint, setDevicePoint] = useState(null);
  const [locating, setLocating] = useState(false);
  const [status, setStatus] = useState('');
  const [pinText, setPinText] = useState('');
  const locationRequest = useRef(0);
  const currentAddress = useRef(profile?.addressText?.trim() ?? '');
  const previousCity = useRef(city);
  const selectedPoint = point?.city === city ? point : null;
  const localPreview = devicePoint?.city === city ? devicePoint : null;

  useEffect(() => () => { locationRequest.current += 1; }, []);

  const clearPoint = useCallback((message) => {
    locationRequest.current += 1;
    setPoint(null);
    setDevicePoint(null);
    setPinText('');
    setLocating(false);
    setStatus(message);
  }, []);

  useEffect(() => {
    if (previousCity.current === city) return;
    previousCity.current = city;
    clearPoint('Set a delivery point for the selected city.');
  }, [city, clearPoint]);

  function changeAddress(event) {
    const value = event.target.value.trim();
    if (value === currentAddress.current) return;
    currentAddress.current = value;
    clearPoint(selectedPoint || localPreview || locating ? 'Address changed. Set the delivery point again.' : '');
  }

  function locate() {
    if (!navigator.geolocation) {
      setStatus('Device location is unavailable. You can use a map pin instead.');
      return;
    }
    const request = ++locationRequest.current;
    setLocating(true);
    setDevicePoint(null);
    setStatus('');
    navigator.geolocation.getCurrentPosition(({ coords }) => {
      if (request !== locationRequest.current) return;
      setLocating(false);
      const position = parseDeliveryPoint(formatDeliveryPoint(coords.latitude, coords.longitude) ?? '');
      if (!position) {
        setStatus('Could not read a delivery point from this device. You can use a map pin.');
        return;
      }
      setDevicePoint({ ...position, accuracy: coords.accuracy, city });
    }, () => {
      if (request !== locationRequest.current) return;
      setLocating(false);
      setStatus('Could not get your current location. Use a map pin or allow location access and try again.');
    }, { enableHighAccuracy: true, maximumAge: 0, timeout: 10000 });
  }

  function choose(position) {
    locationRequest.current += 1;
    setLocating(false);
    setDevicePoint(null);
    setPoint({ ...position, city });
    setStatus('Delivery point selected. Save the form to use it for checkout.');
  }

  function useMapPin() {
    const position = parseDeliveryPoint(pinText);
    if (!position) {
      setStatus('Paste the pin’s coordinates or a map link that contains them. Short share links need to be opened in Maps first.');
      return;
    }
    choose(position);
    setPinText('');
  }

  return (
    <details className="delivery-fields">
      <summary>Delivery location <span className="field-note">Optional for browsing</span></summary>
      <div className="delivery-fields-content">
        <p className="field-note">Enter your address and set a delivery point for ETA and checkout.</p>
        <label>Delivery address <input name="addressText" autoComplete="street-address" maxLength={500}
          defaultValue={profile?.addressText ?? ''} onChange={changeAddress} /></label>
        <div className="delivery-location-actions">
          <button className="button button-outline" type="button" disabled={locating} onClick={locate}>
            {locating ? 'Finding location…' : 'Use current location'}
          </button>
        </div>
        {localPreview && (
          <div className="delivery-point-review">
            <p className="field-note">Confirm that this is where you want the order delivered.
              {Number.isFinite(localPreview.accuracy) && ` Estimated accuracy: ${Math.max(1, Math.round(localPreview.accuracy))} m.`}
            </p>
            <div className="delivery-location-actions">
              <button className="button button-outline" type="button" onClick={() => choose(localPreview)}>Use this point</button>
              <a className="button button-link" href={mapLink(localPreview)} target="_blank" rel="noreferrer">Review on map</a>
            </div>
          </div>
        )}
        <details className="delivery-pin">
          <summary>Use a map pin</summary>
          <div className="delivery-fields-content">
            <p className="field-note">In Maps, pick your building entrance. Copy the pin’s coordinates or a link that contains them.</p>
            <a className="delivery-map-link" href={MAPS} target="_blank" rel="noreferrer">Open Google Maps</a>
            <label>Map pin <input value={pinText} onChange={(event) => setPinText(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                  event.preventDefault();
                  useMapPin();
                }
              }} placeholder="Paste coordinates or a map link" maxLength={2048} /></label>
            <button className="button button-outline location-pin-button" type="button" onClick={useMapPin}>Set delivery point</button>
          </div>
        </details>
        <input type="hidden" name="lat" value={selectedPoint?.lat ?? ''} />
        <input type="hidden" name="lng" value={selectedPoint?.lng ?? ''} />
        {selectedPoint && (
          <div className="delivery-location-actions">
            <span className="field-note">Delivery point selected</span>
            <a className="button button-link" href={mapLink(selectedPoint)} target="_blank" rel="noreferrer">View selected point</a>
            <button className="button button-link" type="button" onClick={() => clearPoint('Delivery point cleared.')}>
              Clear point
            </button>
          </div>
        )}
        <span className="field-note" role="status">{status}</span>
      </div>
    </details>
  );
}
