import { useRef, useState } from 'react';
import { parseGroupMessage, resolveGroupDish } from './groupChat.js';

const QUANTITY_LIMIT = 2147483647;
const HELP = 'Try “show menu”, “add 2 masala dosas”, “make it three”, “show cart” or “preview order”.';

export function GroupChatComposer({
  group, menu, busy, hasPreview, setLine, removeLine, requestPreview, confirmPreview, declinePreview,
  refreshCart, openMenu, postMessage, members, sendMessage,
}) {
  const [draft, setDraft] = useState('');
  const [mention, setMention] = useState(null);
  const input = useRef(null);
  const submitting = useRef(false);
  const host = group.hostUserId === group.currentUserId;

  function updateDraft(event) {
    const { value, selectionStart } = event.target;
    setDraft(value);
    const beforeCaret = value.slice(0, selectionStart);
    const start = beforeCaret.lastIndexOf('@');
    setMention(start >= 0 && (start === 0 || /\s/.test(beforeCaret[start - 1])) ? {
      start, end: selectionStart, query: beforeCaret.slice(start + 1).toLocaleLowerCase(),
    } : null);
  }

  function insertMention(name) {
    const tag = `@${name} `;
    const next = `${draft.slice(0, mention.start)}${tag}${draft.slice(mention.end)}`;
    if (next.length > 500) return;
    const end = mention.start + tag.length;
    setDraft(next);
    setMention(null);
    window.requestAnimationFrame(() => {
      input.current?.focus();
      input.current?.setSelectionRange(end, end);
    });
  }

  async function handleCommand(command) {
    if (command.kind === 'confirm' || command.kind === 'decline') {
      if (host && hasPreview) {
        if (command.kind === 'confirm') await confirmPreview();
        else declinePreview();
      } else postMessage('There’s no checkout preview waiting for your approval.');
      return;
    }
    if (command.kind === 'preview') {
      if (!host) postMessage('The host can review and confirm the group order.');
      else if (!group.items.length) postMessage('Add a dish before previewing the group order.');
      else if (hasPreview) postMessage('The order is ready to review in chat. Approve it or keep editing.');
      else await requestPreview();
      return;
    }
    if (command.kind === 'menu') {
      openMenu();
      return;
    }
    if (command.kind === 'cart') {
      await refreshCart();
      return;
    }
    if (command.kind === 'help') {
      postMessage(HELP);
      return;
    }

    const mine = group.items.filter((item) => item.memberUserId === group.currentUserId);
    const items = command.kind === 'add' ? menu?.dishes : mine;
    if (!items) {
      postMessage('The menu is still loading. Try again in a moment.');
      return;
    }
    const matches = resolveGroupDish(command.dish, items);
    if (matches.length !== 1) {
      const hint = matches.length ? matches.slice(0, 4).map((dish) => dish.name ?? dish.dishId).join(', ') : '';
      postMessage(hint ? `Which dish do you mean? ${hint}` : (
        command.kind === 'add' ? 'I couldn’t match that dish. Open the menu to see the available dishes.'
          : 'I couldn’t find that dish among your items in the group cart.'
      ));
      return;
    }
    const { dishId } = matches[0];
    if (command.kind === 'remove') {
      await removeLine(dishId);
      return;
    }
    const alreadyInCart = mine.find((item) => item.dishId === dishId)?.quantity ?? 0;
    const quantity = command.kind === 'add' ? alreadyInCart + command.quantity : command.quantity;
    if (!Number.isSafeInteger(command.quantity) || command.quantity < 1 || quantity > QUANTITY_LIMIT) {
      postMessage('Enter a positive whole-number quantity for the dish.');
      return;
    }
    await setLine(dishId, quantity);
  }

  async function submit(event) {
    event.preventDefault();
    const message = draft.trim();
    if (!message || busy || submitting.current) return;
    submitting.current = true;
    setDraft('');
    setMention(null);
    try {
      const command = parseGroupMessage(message);
      const approvalOutsideCheckout = !hasPreview && ['confirm', 'decline'].includes(command.kind);
      if (command.kind === 'chat' || approvalOutsideCheckout) {
        if (!await sendMessage(message)) setDraft(message);
      } else {
        postMessage(message, 'user');
        await handleCommand(command);
      }
    } finally {
      submitting.current = false;
    }
  }

  if (group.status !== 'OPEN') return null;
  const choices = mention ? [{ userId: null, displayName: 'Genie' }, ...members]
    .filter(({ displayName }) => displayName.toLocaleLowerCase().startsWith(mention.query)) : [];
  return (
    <form className="group-chat-form" onSubmit={submit} onKeyDown={(event) => {
      if (event.key === 'Escape') setMention(null);
    }}>
      {choices.length > 0 && <div className="group-chat-mentions" role="group" aria-label="Mention a person or Genie">
        {choices.map(({ userId, displayName }) => <button key={userId ?? 'genie'} type="button"
          className="button button-outline" onClick={() => insertMention(displayName)} disabled={busy}>@{displayName}</button>)}
      </div>}
      <label className="sr-only" htmlFor="group-chat-input">Message for group chat</label>
      <input id="group-chat-input" ref={input} value={draft} onChange={updateDraft}
        placeholder={hasPreview ? 'Say yes to approve or no to keep editing' : 'Message the group or mention @Genie'}
        maxLength={500} required disabled={busy} />
      <button className="button button-primary" type="submit" disabled={busy || !draft.trim()}>Send</button>
    </form>
  );
}
