import assert from 'node:assert/strict';
import { test } from 'node:test';
import { catalogueDishes } from '../src/catalogue.js';

const dishes = Array.from({ length: 14 }, (_, index) => ({
  dishId: `D${index + 1}`,
  restaurantId: 'R1',
  name: `Dish ${index + 1}`,
  restaurantName: 'Test Kitchen',
}));

test('chat preserves ten dish cards in the order received', () => {
  const requested = dishes.slice(0, 10);
  assert.deepEqual(catalogueDishes([null, requested[0], ...requested]), requested);
});

test('chat catalogue stays within the history payload limit', () => {
  assert.deepEqual(catalogueDishes(dishes), dishes.slice(0, 12));
});
