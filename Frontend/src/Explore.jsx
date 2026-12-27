import { useEffect, useState } from 'react';
import { browseCatalogue, browseRestaurantMenu } from './api.js';
import './explore.css';

const emptyFilters = { query: '', cuisine: '', maxPrice: '', minSpice: '', maxEtaMinutes: '' };
const PAGE_SIZE = 6;
const catalogueId = /^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$/;
const rupees = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', minimumFractionDigits: 0, maximumFractionDigits: 2,
});
const diets = { veg: 'Vegetarian', egg: 'Contains egg', nonveg: 'Non-vegetarian' };

function ExploreFilters({ values, metadata, loading, onChange, onApply, onReset }) {
  const hasFilters = Object.values(values).some((value) => value.trim());

  function change(event) {
    onChange({ ...values, [event.target.name]: event.target.value });
  }

  return (
    <form className="explore-filters" onSubmit={onApply} aria-label="Catalogue filters">
      <label className="explore-search">Dish or restaurant
        <input type="search" name="query" value={values.query} onChange={change}
          placeholder="Search for dosa, biryani, or a restaurant" maxLength={120} />
      </label>
      <div className="explore-options">
        <label>Cuisine
          <select name="cuisine" value={values.cuisine} onChange={change}>
            <option value="">Any cuisine</option>
            {metadata?.cuisines.map((cuisine) => <option key={cuisine} value={cuisine}>{cuisine}</option>)}
          </select>
        </label>
        <label>Max per dish (₹)
          <input name="maxPrice" type="number" inputMode="decimal" min="0" max="9999999999.99" step="0.01"
            placeholder="Saved budget" value={values.maxPrice} onChange={change} />
        </label>
        <label>Minimum spice
          <select name="minSpice" value={values.minSpice} onChange={change}>
            <option value="">Any spice level</option>
            {[1, 2, 3, 4, 5].map((level) => <option key={level} value={level}>{level} / 5</option>)}
          </select>
        </label>
        <label>Max ETA (min)
          <input name="maxEtaMinutes" type="number" inputMode="numeric" min="0" max="2147483647" step="1"
            value={values.maxEtaMinutes} onChange={change} disabled={!metadata?.hasDeliveryPoint}
            aria-describedby={metadata && !metadata.hasDeliveryPoint ? 'explore-eta-hint' : undefined} />
        </label>
      </div>
      <div className="explore-filter-footer">
        <div className="explore-actions">
          <button className="button button-primary" type="submit" disabled={loading}>
            {loading ? 'Searching…' : 'Search'}
          </button>
          {hasFilters && <button className="button button-outline" type="button" onClick={onReset}>Clear filters</button>}
        </div>
        {metadata && !metadata.hasDeliveryPoint && (
          <p id="explore-eta-hint">Add a delivery point in Preferences to filter by ETA.</p>
        )}
      </div>
    </form>
  );
}

function ExploreDish({ dish, restaurant, filters, onSelectDish }) {
  const [error, setError] = useState('');
  const diet = dish.vegType === 'veg' && dish.jainFriendly ? 'Jain-friendly' : diets[dish.vegType];

  function selectDish() {
    const message = onSelectDish({
      ...dish, restaurantId: restaurant.restaurantId, restaurantName: restaurant.restaurantName,
      ...(filters.maxEtaMinutes ? { cartLimits: { maxEtaMinutes: Number(filters.maxEtaMinutes) } } : {}),
    });
    setError(message ?? '');
  }

  return (
    <li className="explore-dish">
      <div className="explore-dish-info">
        <h3>{dish.name}</h3>
        <p>{[diet, `Spice ${dish.spiceLevel}/5`, dish.etaMinutes != null && `${dish.etaMinutes} min ETA`]
          .filter(Boolean).join(' · ')}</p>
      </div>
      <div className="explore-dish-action">
        <strong>{rupees.format(dish.price)}</strong>
        <button className="button button-outline" type="button"
          aria-label={`Add ${dish.name} from ${restaurant.restaurantName} to cart`}
          onClick={selectDish}>
          Add to cart
        </button>
      </div>
      {error && <p className="explore-dish-error" role="alert">{error}</p>}
    </li>
  );
}

function ExploreRestaurant({ token, restaurant, filters, onSelectDish, onUnauthorized }) {
  const [expanded, setExpanded] = useState(false);
  const [menu, setMenu] = useState(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);
  const { restaurantId, restaurantName, cuisine, rating, matchingDishes, matchCount } = restaurant;

  useEffect(() => {
    if (!expanded) return;
    const request = new AbortController();
    browseRestaurantMenu(token, restaurantId, filters, request.signal).then((result) => {
      if (!request.signal.aborted) setMenu(result.matchingDishes);
    }).catch((failure) => {
      if (request.signal.aborted) return;
      if (failure.status === 401) onUnauthorized();
      else setError(failure.message);
    });
    return () => request.abort();
  }, [expanded, restaurantId, token, filters, attempt, onUnauthorized]);

  function toggleMenu() {
    setMenu(null);
    setError('');
    setExpanded(!expanded);
  }

  function retryMenu() {
    setError('');
    setAttempt((count) => count + 1);
  }

  return (
    <article className="explore-restaurant" aria-labelledby={`explore-name-${restaurantId}`}>
      <header className="explore-restaurant-heading">
        <div>
          <h2 id={`explore-name-${restaurantId}`}>{restaurantName}</h2>
          <p>{cuisine} · {rating.toFixed(1)}/5</p>
        </div>
        {matchCount > matchingDishes.length && (
          <button className="button button-outline" type="button" aria-expanded={expanded}
            aria-controls={`explore-menu-${restaurantId}`} onClick={toggleMenu}>
            {expanded ? 'Show fewer dishes' : `Show all ${matchCount} dishes`}
          </button>
        )}
      </header>
      <div id={`explore-menu-${restaurantId}`}>
        <ul className="explore-dishes">
          {(menu || matchingDishes).filter((dish) => catalogueId.test(dish.dishId)).map((dish) => (
            <ExploreDish key={dish.dishId} dish={dish} restaurant={restaurant} filters={filters} onSelectDish={onSelectDish} />
          ))}
        </ul>
        {expanded && !menu && !error && <p className="explore-menu-note" role="status">Loading the matching menu…</p>}
        {expanded && error && (
          <div className="explore-menu-note explore-error">
            <p role="alert">{error}</p>
            <button type="button" className="button button-outline" onClick={retryMenu}>Retry menu</button>
          </div>
        )}
      </div>
    </article>
  );
}

function SignedInExplore({ token, onUnauthorized, onSelectDish }) {
  const [values, setValues] = useState(emptyFilters);
  const [applied, setApplied] = useState({});
  const [result, setResult] = useState(null);
  const [metadata, setMetadata] = useState(null);
  const [error, setError] = useState('');
  const [visible, setVisible] = useState(PAGE_SIZE);
  const loading = !result && !error;

  useEffect(() => {
    const request = new AbortController();
    browseCatalogue(token, applied, request.signal).then((data) => {
      if (request.signal.aborted) return;
      setMetadata((previous) => ({
        city: data.city, hasDeliveryPoint: data.hasDeliveryPoint,
        cuisines: Object.keys(applied).length && previous ? previous.cuisines : data.cuisines,
      }));
      setResult(data);
    }).catch((failure) => {
      if (request.signal.aborted) return;
      if (failure.status === 401) onUnauthorized();
      else setError(failure.message);
    });
    return () => request.abort();
  }, [token, applied, onUnauthorized]);

  function search(next) {
    setResult(null);
    setError('');
    setVisible(PAGE_SIZE);
    setApplied(next);
  }

  function apply(event) {
    event.preventDefault();
    const filters = Object.fromEntries(new FormData(event.currentTarget));
    search(Object.fromEntries(Object.entries(filters).map(([key, value]) => [key, value.trim()])
      .filter(([, value]) => value)));
  }

  function reset() {
    setValues(emptyFilters);
    search({});
  }

  return (
    <>
      <header className="explore-intro">
        <h1 id="explore-title">Explore {metadata ? `in ${metadata.city}` : 'Twiggy'}</h1>
        <p>Browse dishes that fit your saved diet, allergens, and budget.</p>
      </header>
      <ExploreFilters values={values} metadata={metadata} loading={loading}
        onChange={setValues} onApply={apply} onReset={reset} />
      {loading && <p className="explore-status" role="status">Finding matching dishes…</p>}
      {error && (
        <div className="explore-status explore-error">
          <p role="alert">{error}</p>
          <button type="button" className="button button-outline" onClick={() => search({ ...applied })}>Retry search</button>
        </div>
      )}
      {result && !result.restaurants.length && (
        <p className="explore-status" role="status">
          {Object.keys(applied).length ? 'No matches. Try a different dish or loosen your search filters.' :
            'No open restaurants currently have dishes that fit your preferences.'}
        </p>
      )}
      {result?.restaurants.length > 0 && (
        <section className="explore-results" aria-label="Matching restaurants">
          <p className="explore-count" role="status">
            {result.restaurants.length} matching {result.restaurants.length === 1 ? 'restaurant' : 'restaurants'}
          </p>
          {result.restaurants.slice(0, visible).map((restaurant) => (
            <ExploreRestaurant key={restaurant.restaurantId} token={token} restaurant={restaurant}
              filters={applied} onSelectDish={onSelectDish} onUnauthorized={onUnauthorized} />
          ))}
          {visible < result.restaurants.length && (
            <button className="button button-outline explore-more" type="button" onClick={() => setVisible(visible + PAGE_SIZE)}>
              Show more restaurants
            </button>
          )}
        </section>
      )}
    </>
  );
}

export function Explore({ token, onUnauthorized, onSignIn, onSelectDish }) {
  return (
    <main className="workspace explore-page" aria-labelledby="explore-title">
      {token ? (
        <SignedInExplore key={token} token={token} onUnauthorized={onUnauthorized} onSelectDish={onSelectDish} />
      ) : (
        <section className="explore-intro explore-sign-in">
          <h1 id="explore-title">Explore Twiggy</h1>
          <p>Sign in to browse restaurants in your delivery city.</p>
          <button className="button button-primary" type="button" onClick={onSignIn}>Sign in</button>
        </section>
      )}
    </main>
  );
}
