import assert from 'node:assert/strict';
import test from 'node:test';
import { groupSuggestionChoices, mergeGroupMessages, parseGroupMessage, resolveGroupDish } from '../src/groupChat.js';

test('placing language opens a preview and a bare explicit yes is a separate action', () => {
  assert.deepEqual(parseGroupMessage('Place the group order'), { kind: 'preview' });
  assert.deepEqual(parseGroupMessage('Yes, place the order.'), { kind: 'confirm' });
  assert.deepEqual(parseGroupMessage('Not now'), { kind: 'decline' });
  assert.deepEqual(parseGroupMessage('Yes, add more dosa'), { kind: 'chat' });
});

test('natural food questions and mentions use shared chat alongside the explicit help command', () => {
  assert.deepEqual(parseGroupMessage('What should we have today?'), { kind: 'chat' });
  assert.deepEqual(parseGroupMessage('@Priya, how about dosa?'), { kind: 'chat' });
  assert.deepEqual(parseGroupMessage('Show commands'), { kind: 'help' });
});

test('messages delivered by history, WebSocket replay and send response appear once', () => {
  const first = { id: 8, text: 'Anybody want dosa?' };
  const last = { id: 10, text: 'Two options are available.' };
  assert.deepEqual(mergeGroupMessages([last], [first, last]), [first, last]);
});

test('group suggestions keep their order and omit duplicates and dishes missing from the current menu', () => {
  const dosa = { dishId: 'D001', name: 'Dosa' };
  const rice = { dishId: 'D002', name: 'Lemon Rice' };
  assert.deepEqual(groupSuggestionChoices(['D002', 'D003', 'D001', 'D002'], [dosa, rice]), [rice, dosa]);
});

test('item requests distinguish adding a quantity from setting it and removing the item', () => {
  assert.deepEqual(parseGroupMessage('Add 2 masala dosas to our group cart'), {
    kind: 'add', dish: 'masala dosas', quantity: 2,
  });
  assert.deepEqual(parseGroupMessage('Make it three'), { kind: 'set', dish: 'it', quantity: 3 });
  assert.deepEqual(parseGroupMessage('Set the quantity of vada to 4'), { kind: 'set', dish: 'vada', quantity: 4 });
  assert.deepEqual(parseGroupMessage('Remove masala dosa from the group cart'), { kind: 'remove', dish: 'masala dosa' });
});

test('exact names and identifiers are preferred and ambiguous mentions return a choice', () => {
  const dishes = [
    { name: 'Masala Dosa', dishId: 'D001' },
    { name: 'Plain Dosa', dishId: 'D002' },
    { name: 'Medu Vada', dishId: 'D003' },
  ];
  assert.deepEqual(resolveGroupDish('masala dosas', dishes), [dishes[0]]);
  assert.deepEqual(resolveGroupDish('d003', dishes), [dishes[2]]);
  assert.deepEqual(resolveGroupDish('dosa', dishes), dishes.slice(0, 2));
  assert.deepEqual(resolveGroupDish('it', dishes.slice(1)), dishes.slice(1));
  assert.deepEqual(resolveGroupDish('idli', dishes), []);
});
