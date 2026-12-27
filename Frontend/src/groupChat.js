const spokenQuantities = {
  one: 1, two: 2, three: 3, four: 4, five: 5, six: 6, seven: 7, eight: 8, nine: 9, ten: 10,
};
const quantityPattern = `(?:\\d+|${Object.keys(spokenQuantities).join('|')})`;
const addLine = new RegExp(`^add(?: (${quantityPattern})(?: ?[x×])?)? (.+)$`, 'i');
const setLine = new RegExp(
  `^(?:set|make|change) (?:(?:the )?quantity (?:of|for) )?(.+?) (?:to )?(${quantityPattern})$`, 'i',
);

function clean(text) {
  return text.normalize('NFKC').toLowerCase().replace(/[’]/g, "'").trim();
}

function dishWords(text) {
  return clean(text).replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
}

export function parseGroupMessage(value) {
  const message = clean(value).replace(/[.!?।]+$/, '').trim().replace(/^please\s+|\s+please$/g, '');
  if (/^(?:yes|haan|हाँ|confirm|confirm order|confirm and place order|yes,? place (?:the )?order)$/.test(message)) {
    return { kind: 'confirm' };
  }
  if (/^(?:no|nahi|नहीं|not now|decline|do not place (?:the )?order|don't place (?:the )?order)$/.test(message)) {
    return { kind: 'decline' };
  }
  if (/^(?:(?:show|open|view) (?:the )?)?menu$/.test(message)) return { kind: 'menu' };
  if (/^(?:(?:show|refresh|view) (?:the |my |our )?)?(?:group )?cart$/.test(message)) return { kind: 'cart' };
  if (/^(?:help|show commands|what can i do)$/.test(message)) return { kind: 'help' };
  if (/^(?:checkout|check out|(?:preview|review|place) (?:the |my |our )?(?:group )?order)$/.test(message)) {
    return { kind: 'preview' };
  }

  const add = addLine.exec(message.replace(/\s+to (?:my |the |our )?(?:group )?cart$/, ''));
  if (add) return { kind: 'add', dish: add[2], quantity: add[1] ? (spokenQuantities[add[1]] ?? Number(add[1])) : 1 };

  const set = setLine.exec(message);
  if (set) return { kind: 'set', dish: set[1], quantity: spokenQuantities[set[2]] ?? Number(set[2]) };

  const remove = /^(?:remove|delete) (.+?)(?: from (?:my |the |our )?(?:group )?cart)?$/.exec(message);
  if (remove) return { kind: 'remove', dish: remove[1] };

  return { kind: 'chat' };
}

export function mergeGroupMessages(previous, incoming) {
  const messages = new Map(previous.map((message) => [message.id, message]));
  for (const message of incoming) messages.set(message.id, message);
  return [...messages.values()].sort((first, second) => first.id - second.id);
}

export function groupSuggestionChoices(dishIds, dishes = []) {
  const menu = new Map(dishes.map((dish) => [dish.dishId, dish]));
  return [...new Set(dishIds)].map((id) => menu.get(id)).filter(Boolean);
}

export function resolveGroupDish(query, dishes) {
  if (query === 'it') return dishes;
  const target = dishWords(query);
  if (!target) return [];
  const exact = dishes.filter((dish) => dishWords(dish.dishId) === target || dishWords(dish.name ?? '') === target);
  if (exact.length) return exact;
  const singular = target.replace(/s$/, '');
  return dishes.filter(({ name }) => {
    const words = dishWords(name ?? '').replace(/s$/, '');
    return ` ${words} `.includes(` ${singular} `);
  });
}
