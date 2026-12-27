import { useEffect, useState } from 'react';
import { loadWeather } from './api.js';
import { Icon } from './Icon.jsx';

const REFRESH_MS = 5 * 60 * 1000;

export function WeatherChip({ token, onUnauthorized }) {
  const [current, setCurrent] = useState(null);
  const [unavailable, setUnavailable] = useState(false);

  useEffect(() => {
    const request = new AbortController();
    let timer;
    async function refresh() {
      try {
        const result = await loadWeather(token, request.signal);
        if (!request.signal.aborted) {
          setCurrent(result);
          setUnavailable(!result.weather);
        }
      } catch (error) {
        if (request.signal.aborted) return;
        setCurrent(null);
        setUnavailable(true);
        if (error.status === 401) onUnauthorized();
      } finally {
        if (!request.signal.aborted) timer = window.setTimeout(refresh, REFRESH_MS);
      }
    }
    void refresh();
    return () => {
      request.abort();
      window.clearTimeout(timer);
    };
  }, [token, onUnauthorized]);

  const conditions = current?.weather;
  if (!conditions || !Number.isFinite(conditions.temperatureC)) {
    return <span className="weather-chip">{unavailable ? 'Weather unavailable' : 'Checking local weather…'}</span>;
  }
  return (
    <div className="weather-chip" aria-label={`Current conditions in ${current.city}`}>
      <Icon name="thermometer" size={17} />
      <strong className="weather-chip-value">{Math.round(conditions.temperatureC)}°C</strong>
      <span className="weather-chip-detail">{current.city} · {conditions.condition}</span>
      <a className="weather-source" href="https://open-meteo.com/" target="_blank" rel="noreferrer">Open-Meteo</a>
    </div>
  );
}
