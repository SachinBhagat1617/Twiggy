import { Icon } from './Icon.jsx';
import './shopping.css';

const rupees = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', minimumFractionDigits: 0, maximumFractionDigits: 2,
});

const dietLabels = new Map([
  ['veg', 'Vegetarian'],
  ['egg', 'Contains egg'],
  ['nonveg', 'Non-vegetarian'],
]);

function DishDetail({ icon, label, children }) {
  return (
    <div className="catalogue-detail">
      <dt><Icon name={icon} size={14} /><span className="shopping-sr-only">{label}</span></dt>
      <dd>{children}</dd>
    </div>
  );
}

function DishCard({ dish, onToggleDish, selected, disabled }) {
  const diet = dish.vegType === 'veg' && dish.jainFriendly ? 'Jain-friendly' : dietLabels.get(dish.vegType);
  const hasPrice = Number.isFinite(dish.price) && dish.price >= 0;
  const hasEta = Number.isFinite(dish.etaMinutes) && dish.etaMinutes >= 0;
  const hasRating = Number.isFinite(dish.rating) && dish.rating >= 0 && dish.rating <= 5;
  const hasSpice = Number.isInteger(dish.spiceLevel) && dish.spiceLevel >= 0 && dish.spiceLevel <= 5;

  return (
    <li className={`catalogue-card${selected ? ' catalogue-card-selected' : ''}`}>
      <div className="catalogue-card-top">
        {diet && (
          <span className="catalogue-diet" data-diet={dish.vegType}>
            <Icon name={dish.vegType === 'veg' ? 'leaf' : 'utensils'} size={13} />{diet}
          </span>
        )}
      </div>
      <div className="catalogue-card-name">
        <h3>{dish.name}</h3>
        <p className="catalogue-restaurant">{dish.restaurantName}</p>
      </div>
      {(hasEta || hasRating || hasSpice) && (
        <dl className="catalogue-details">
          {hasEta && <DishDetail icon="clock" label="Delivery estimate">{dish.etaMinutes} min</DishDetail>}
          {hasRating && <DishDetail icon="star" label="Rating">{dish.rating.toFixed(1)}/5</DishDetail>}
          {hasSpice && <DishDetail icon="flame" label="Spice level">{dish.spiceLevel}/5</DishDetail>}
        </dl>
      )}
      {dish.reason && <p className="catalogue-reason">{dish.reason}</p>}
      <div className="catalogue-card-footer">
        {hasPrice && <strong>{rupees.format(dish.price)}</strong>}
        <button className="button button-outline catalogue-choose" type="button" disabled={disabled} aria-pressed={selected}
          aria-label={`Select ${dish.name} from ${dish.restaurantName}`} onClick={() => onToggleDish(dish)}>
          <Icon name={selected ? 'check' : 'plus'} size={16} />{selected ? 'Selected' : 'Select dish'}
        </button>
      </div>
    </li>
  );
}

export function DishCatalogue({ dishes, onToggleDish, selectedDishIds, disabled }) {
  return (
    <section className="dish-catalogue dish-catalogue-interactive" aria-label="Dishes">
      <ul className="catalogue-grid">
        {dishes.map((dish) => (
          <DishCard key={dish.dishId} dish={dish} onToggleDish={onToggleDish}
            selected={selectedDishIds.has(dish.dishId)} disabled={disabled} />
        ))}
      </ul>
    </section>
  );
}
