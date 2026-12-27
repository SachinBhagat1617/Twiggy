const decimal = '[+-]?(?:\\d+(?:\\.\\d+)?|\\.\\d+)';
const coordinate = new RegExp(`^${decimal}$`);
const pair = new RegExp(`^(${decimal})(?:\\s*,\\s*|\\s+)(${decimal})$`);

const googleMapsHosts = new Set([
  'google.com', 'www.google.com', 'maps.google.com',
  'google.co.in', 'www.google.co.in', 'maps.google.co.in',
]);
const openStreetMapHosts = new Set(['openstreetmap.org', 'www.openstreetmap.org']);

function normalizePoint(lat, lng) {
  if (!Number.isFinite(lat) || Math.abs(lat) > 90 || !Number.isFinite(lng) || Math.abs(lng) > 180) return null;
  return { lat: Number(lat.toFixed(6)) || 0, lng: Number(lng.toFixed(6)) || 0 };
}

function parsePair(value) {
  const match = pair.exec(value.trim());
  return match ? normalizePoint(Number(match[1]), Number(match[2])) : null;
}

function parseMapLink(value) {
  let url;
  try {
    url = new URL(value);
  } catch {
    return null;
  }
  if (url.protocol !== 'https:' || url.username || url.password || url.port) return null;

  const { hostname, pathname, searchParams } = url;
  if (googleMapsHosts.has(hostname) && (pathname === '/maps' || pathname.startsWith('/maps/'))) {
    const queries = [...searchParams.getAll('query'), ...searchParams.getAll('q')];
    return queries.length === 1 ? parsePair(queries[0]) : null;
  }
  if (!openStreetMapHosts.has(hostname)) return null;

  const latitudes = searchParams.getAll('mlat');
  const longitudes = searchParams.getAll('mlon');
  if (latitudes.length !== 1 || longitudes.length !== 1) return null;
  const latitude = latitudes[0].trim();
  const longitude = longitudes[0].trim();
  if (!coordinate.test(latitude) || !coordinate.test(longitude)) return null;
  return normalizePoint(Number(latitude), Number(longitude));
}

export function parseDeliveryPoint(value) {
  if (typeof value !== 'string' || !value.trim()) return null;
  return parsePair(value) ?? parseMapLink(value.trim());
}

export function formatDeliveryPoint(lat, lng) {
  const point = normalizePoint(lat, lng);
  return point ? `${point.lat.toFixed(6)}, ${point.lng.toFixed(6)}` : null;
}
