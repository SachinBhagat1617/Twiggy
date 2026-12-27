import assert from 'node:assert/strict';
import { test } from 'node:test';
import { formatDeliveryPoint, parseDeliveryPoint } from '../src/deliveryPoint.js';

test('accepts decimal latitude and longitude in range and rounds to six places', () => {
  assert.deepEqual(parseDeliveryPoint(' 12.1234568, -77.8765432 '), { lat: 12.123457, lng: -77.876543 });
  assert.deepEqual(parseDeliveryPoint('+.5\t -0.25'), { lat: 0.5, lng: -0.25 });
  assert.deepEqual(parseDeliveryPoint('90, -180'), { lat: 90, lng: -180 });
  assert.deepEqual(parseDeliveryPoint('-90, 180'), { lat: -90, lng: 180 });
  assert.deepEqual(parseDeliveryPoint('-0, -0.0000004'), { lat: 0, lng: 0 });
});

test('accepts explicit coordinate pins in supported HTTPS map links', () => {
  const expected = { lat: 12.3, lng: 77.4 };
  assert.deepEqual(parseDeliveryPoint('https://www.google.com/maps/search/?api=1&query=12.3%2C77.4'), expected);
  assert.deepEqual(parseDeliveryPoint('https://maps.google.co.in/maps?q=12.3,+77.4'), expected);
  assert.deepEqual(parseDeliveryPoint('https://www.openstreetmap.org/?mlat=12.3&mlon=77.4#map=16/45/60'), expected);
});

test('rejects non-coordinate input, untrusted links and ambiguous or invalid points', () => {
  for (const value of [
    undefined, null, {}, '', 'Example locality, Bengaluru', '12.3', '12.3, 77.4, 5', '1e1, 20',
    '90.0000001, 0', '0, -180.0000001', '0, 360', 'Infinity, 1',
    'https://www.google.com/maps/@12.3,77.4,16z', 'https://www.openstreetmap.org/#map=16/12.3/77.4',
    'https://maps.app.goo.gl/example', 'http://www.google.com/maps?q=12.3,77.4',
    'https://www.google.com.evil.example/maps?q=12.3,77.4', 'https://example@www.google.com/maps?q=12.3,77.4',
    'https://www.google.com/mapsearch?q=12.3,77.4', 'https://www.google.com/maps?q=Example+locality',
    'https://www.google.com/maps?query=12.3,77.4&q=10,20', 'https://www.google.com/maps?q=0,181',
    'https://www.openstreetmap.org/?mlat=12.3', 'https://www.openstreetmap.org/?mlat=&mlon=77.4',
    'https://www.openstreetmap.org/?mlat=12.3&mlat=0&mlon=77.4', 'https://www.openstreetmap.org/?mlat=0&mlon=181',
  ]) {
    assert.equal(parseDeliveryPoint(value), null, String(value));
  }
});

test('formats browser coordinates as a six-place pair the parser accepts', () => {
  const value = formatDeliveryPoint(12.3, -77.1234568);
  assert.equal(value, '12.300000, -77.123457');
  assert.deepEqual(parseDeliveryPoint(value), { lat: 12.3, lng: -77.123457 });
  assert.equal(formatDeliveryPoint(-0, 0), '0.000000, 0.000000');
  assert.equal(formatDeliveryPoint(10, 190), null);
  assert.equal(formatDeliveryPoint('10', 77), null);
});
