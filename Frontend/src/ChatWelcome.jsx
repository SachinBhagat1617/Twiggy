import { useEffect, useState } from 'react';
import { loadRecommendations } from './api.js';
import { Icon } from './Icon.jsx';

const starterPrompts = [
  { icon: 'flame', prompt: 'Something spicy under ₹300' },
  { icon: 'clock', prompt: 'Food that arrives in 30 minutes' },
  { icon: 'leaf', prompt: 'Vegetarian food without peanuts' },
];
const meals = new Map([
  ['breakfast', { icon: 'sunrise', label: 'Breakfast', prompt: 'Show me breakfast options' }],
  ['lunch', { icon: 'sun', label: 'Lunch', prompt: 'Find lunch' }],
  ['snacks', { icon: 'moon', label: 'Night snacks', prompt: 'Show me snacks' }],
]);

const currency = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', maximumFractionDigits: 2,
});
const catalogueId = /^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$/;

function StarterPrompts({ onPrompt, meal }) {
  const prompts = meal ? [meal, ...starterPrompts.slice(0, 2)] : starterPrompts;
  return (
    <div className="suggestions" aria-label="Example requests">
      {prompts.map(({ icon, prompt }) => (
        <button className="suggestion" type="button" key={prompt} onClick={() => onPrompt(prompt)}>
          <Icon name={icon} size={16} />{prompt}<Icon name="arrowRight" size={15} className="suggestion-arrow" />
        </button>
      ))}
    </div>
  );
}

function Recommendations({ token, onPrompt, onUnauthorized }) {
  const [result, setResult] = useState(null);
  const [unavailable, setUnavailable] = useState(false);

  useEffect(() => {
    const request = new AbortController();
    async function load() {
      try {
        const response = await loadRecommendations(token, request.signal);
        if (request.signal.aborted) return;
        if (!Array.isArray(response?.suggestions)) throw new Error('Unexpected recommendations response.');
        setResult(response);
      } catch (error) {
        if (request.signal.aborted) return;
        if (error.status === 401) onUnauthorized();
        else setUnavailable(true);
      }
    }
    void load();
    return () => request.abort();
  }, [token, onUnauthorized]);

  if (unavailable || result === null) {
    return (
      <>
        <p className="recommendations-status" role="status">
          {unavailable ? 'Suggestions are temporarily unavailable.' : 'Finding dishes for you…'}
        </p>
        <StarterPrompts onPrompt={onPrompt} />
      </>
    );
  }

  const dishes = result.suggestions.filter(({ dishId, restaurantId }) => (
    catalogueId.test(dishId ?? '') && catalogueId.test(restaurantId ?? '')
  ));
  const meal = meals.get(result.mealPeriod);
  if (!dishes.length) {
    return (
      <>
        <p className="recommendations-status">No suggestions right now.</p>
        <StarterPrompts onPrompt={onPrompt} meal={meal} />
      </>
    );
  }
  return (
    <section className="food-recommendations" aria-labelledby="food-recommendations-title">
      <div className="recommendation-heading">
        <h3 id="food-recommendations-title">Suggested dishes</h3>
        {meal && <span className="meal-period"><Icon name={meal.icon} size={16} />{meal.label}</span>}
      </div>
      <ul className="food-recommendations-list">
        {dishes.map(({ dishId, restaurantId, dishName, restaurantName, price, etaMinutes, reason }) => (
          <li key={`${restaurantId}-${dishId}`}>
            <button className="food-recommendation" type="button" onClick={() => (
              onPrompt(`Tell me about dish ${dishId} on the menu at restaurant ${restaurantId}.`, dishName)
            )}>
              <strong>{dishName}</strong>
              <span className="food-recommendation-restaurant">{restaurantName}</span>
              <span className="food-recommendation-details">
                <span>{currency.format(price)}</span>
                {etaMinutes != null && <span><Icon name="clock" size={14} />{etaMinutes} min</span>}
              </span>
              {reason && <span className="food-recommendation-reason">{reason}</span>}
            </button>
          </li>
        ))}
      </ul>
      <StarterPrompts onPrompt={onPrompt} meal={meal} />
    </section>
  );
}

export function ChatWelcome({ token, onPrompt, onUnauthorized }) {
  return (
    <div className={token ? 'welcome welcome-personal' : 'welcome'}>
      <div className="welcome-mark"><Icon name="sparkles" size={34} /></div>
      <h2>What sounds good today?</h2>
      <p>Tell Genie what you’re craving, your budget, and anything you need to avoid.</p>
      {token ? <Recommendations token={token} onPrompt={onPrompt} onUnauthorized={onUnauthorized} /> : (
        <StarterPrompts onPrompt={onPrompt} />
      )}
    </div>
  );
}
