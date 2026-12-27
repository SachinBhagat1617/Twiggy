const catalogueId = /^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$/;
const MAX_CATALOGUE_DISHES = 12;

export function catalogueDishes(payload) {
  if (!Array.isArray(payload)) return [];

  const dishes = new Map();
  for (const dish of payload) {
    if (typeof dish?.dishId !== 'string' || !catalogueId.test(dish.dishId)
      || typeof dish.restaurantId !== 'string' || !catalogueId.test(dish.restaurantId)
      || typeof dish.name !== 'string' || !dish.name.trim()
      || typeof dish.restaurantName !== 'string' || !dish.restaurantName.trim()) continue;

    if (!dishes.has(dish.dishId)) dishes.set(dish.dishId, dish);
    if (dishes.size === MAX_CATALOGUE_DISHES) break;
  }
  return [...dishes.values()];
}
