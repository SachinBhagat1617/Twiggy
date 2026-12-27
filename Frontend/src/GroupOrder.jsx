import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ChatAvatar } from './ChatAvatar.jsx';
import { groupApi } from './groupApi.js';
import { groupSuggestionChoices } from './groupChat.js';
import { useSharedGroupChat } from './useSharedGroupChat.js';
import './groupOrder.css';

const GROUP_PAGE = '/genie/group-order';
const INVITE_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const INTEGER_LIMIT = 2_147_483_647;
const MONEY = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
const DIET_LABELS = { veg: 'Vegetarian', egg: 'Contains egg', nonveg: 'Non-vegetarian' };
const CONNECTION_LABELS = {
  connecting: 'Connecting to group chat…',
  live: 'Live group chat',
  refreshing: 'Refreshing group chat…',
  unavailable: 'Group chat unavailable',
};

function fragment() {
  return new URLSearchParams(window.location.hash.slice(1));
}

function inviteCode(value) {
  const input = value.trim();
  if (INVITE_PATTERN.test(input)) return input;
  try {
    const token = new URLSearchParams(new URL(input).hash.slice(1)).get('invite') ?? '';
    return INVITE_PATTERN.test(token) ? token : null;
  } catch {
    return null;
  }
}

function formatDate(value) {
  const date = new Date(value);
  return Number.isFinite(date.getTime()) ? date.toLocaleString() : '';
}

function rememberGroup(groupId) {
  const { pathname, search } = window.location;
  const hash = groupId ? `#group=${encodeURIComponent(groupId)}` : '';
  window.history.replaceState(window.history.state, '', `${pathname}${search}${hash}`);
}

function useGroupData(load, onUnauthorized) {
  const [state, setState] = useState({ data: null, error: '' });
  const [retryCount, setRetryCount] = useState(0);

  useEffect(() => {
    setState({ data: null, error: '' });
    if (!load) return;
    const controller = new AbortController();
    load(controller.signal).then((data) => {
      if (!controller.signal.aborted) setState({ data, error: '' });
    }).catch((error) => {
      if (controller.signal.aborted) return;
      if (error.status === 401) onUnauthorized();
      else setState({ data: null, error: error.message });
    });
    return () => controller.abort();
  }, [load, onUnauthorized, retryCount]);

  return { ...state, retry: () => setRetryCount((previous) => previous + 1) };
}

function LoadError({ error, onRetry }) {
  return <div className="group-load-error">
    <p role="alert">{error}</p>
    <button type="button" className="button button-outline" onClick={onRetry}>Retry</button>
  </div>;
}

function StartGroup({ token, busy, onCreate, onJoin, onUnauthorized }) {
  const [invite, setInvite] = useState(() => fragment().get('invite') ?? '');
  const [inviteError, setInviteError] = useState('');
  const [joiningFromLink] = useState(() => fragment().has('invite'));
  const [showCreate, setShowCreate] = useState(!joiningFromLink);
  const loadRestaurants = useCallback((signal) => groupApi.restaurants(token, signal), [token]);

  function join(event) {
    event.preventDefault();
    const code = inviteCode(invite);
    if (!code) {
      setInviteError('Paste a valid Twiggy invite link or code.');
      return;
    }
    onJoin(code);
  }

  const joinForm = <section className="group-panel" aria-labelledby="group-join-heading">
      <h2 id="group-join-heading">Join a group</h2>
      <p>Paste the invite your host shared. You can add and change your own dishes once you join.</p>
      <form className="group-form" onSubmit={join}>
        <label htmlFor="group-invite">Invite link or code</label>
        <input id="group-invite" value={invite} onChange={(event) => { setInvite(event.target.value); setInviteError(''); }}
          required maxLength={2048} autoCapitalize="none" autoCorrect="off" spellCheck={false}
          aria-invalid={Boolean(inviteError)} aria-describedby={inviteError ? 'group-invite-error' : undefined} />
        {inviteError && <p role="alert" id="group-invite-error">{inviteError}</p>}
        <button className="button button-primary" disabled={busy}>Join group</button>
      </form>
    </section>;
  const createForm = <section className="group-panel" aria-labelledby="group-create-heading">
      <h2 id="group-create-heading">Create a group</h2>
      <p>Choose one restaurant and share an invite so everyone can add their dishes. You’ll review and place the order as the host.</p>
      {showCreate ? <CreateGroupForm load={loadRestaurants} busy={busy} onCreate={onCreate} onUnauthorized={onUnauthorized} /> :
        <button type="button" className="button button-outline" onClick={() => setShowCreate(true)}>Choose a restaurant</button>}
    </section>;
  return <div className="group-grid">
    {joiningFromLink ? <>{joinForm}{createForm}</> : <>{createForm}{joinForm}</>}
  </div>;
}

function CreateGroupForm({ load, busy, onCreate, onUnauthorized }) {
  const { data: restaurants, error, retry } = useGroupData(load, onUnauthorized);

  function create(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const request = { restaurantId: form.get('restaurant') };
    if (form.get('budget') !== '') request.budgetCap = Number(form.get('budget'));
    if (form.get('eta') !== '') request.maxEtaMinutes = Number(form.get('eta'));
    onCreate(request);
  }

  if (error) return <LoadError error={error} onRetry={retry} />;
  if (!restaurants) return <p role="status">Loading restaurants in your city…</p>;
  if (!restaurants.length) return <p>No open restaurants found in your city.</p>;

  return <form className="group-form" onSubmit={create}>
    <label htmlFor="group-restaurant">Restaurant</label>
    <select id="group-restaurant" name="restaurant" defaultValue="" required>
      <option value="" disabled>Choose a restaurant</option>
      {restaurants.map(({ restaurantId, restaurantName, cuisine }) =>
        <option key={restaurantId} value={restaurantId}>{restaurantName}{cuisine ? ` · ${cuisine}` : ''}</option>)}
    </select>
    <div className="group-fields">
      <label>Budget limit (₹, optional)<input name="budget" type="number" min="0" step="0.01" inputMode="decimal" /></label>
      <label>Delivery limit (minutes, optional)<input name="eta" type="number" min="0" max={INTEGER_LIMIT} step="1" inputMode="numeric" /></label>
    </div>
    <button className="button button-primary" disabled={busy}>Create group</button>
  </form>;
}

function GroupDishes({ menu, error, retry, group, busy, selectedDish, setSelectedDish, onSave, disclosure }) {
  const [quantity, setQuantity] = useState('1');
  const chosenItem = group.items.find((item) => item.dishId === selectedDish && item.memberUserId === group.currentUserId);

  useEffect(() => setQuantity(String(chosenItem?.quantity ?? 1)), [selectedDish, chosenItem?.quantity]);

  async function save(event) {
    event.preventDefault();
    if (await onSave(selectedDish, Number(quantity))) setSelectedDish('');
  }

  return <details className="group-menu" ref={disclosure}>
    <summary>Browse menu</summary>
    {error ? <LoadError error={error} onRetry={retry} /> : !menu ? <p role="status">Loading the menu…</p> : (
      menu.open === false ? <p>{menu.restaurantName} is closed.</p> : !menu.dishes.length ? <p>The menu has no dishes available.</p> :
        <form className="group-form" onSubmit={save}>
          <label htmlFor="group-dish">Dish</label>
          <select id="group-dish" required value={selectedDish} onChange={(event) => setSelectedDish(event.target.value)}>
            <option value="" disabled>Choose a dish</option>
            {menu.dishes.map(({ dishId, name, price }) => <option key={dishId} value={dishId}>{name} · {MONEY.format(price)}</option>)}
          </select>
          <label className="group-quantity">Quantity
            <input type="number" value={quantity} onChange={(event) => setQuantity(event.target.value)}
              min="1" max={INTEGER_LIMIT} step="1" inputMode="numeric" required />
          </label>
          <button className="button button-primary" disabled={busy || !selectedDish}>{chosenItem ? 'Update quantity' : 'Add to group cart'}</button>
        </form>
    )}
  </details>;
}

function InvitePanel({ invite, busy, onRevoke }) {
  const [copyStatus, setCopyStatus] = useState('');
  const link = `${window.location.origin}${GROUP_PAGE}#invite=${encodeURIComponent(invite.inviteToken)}`;

  async function copy() {
    try {
      await navigator.clipboard.writeText(link);
      setCopyStatus('Invite copied.');
    } catch {
      setCopyStatus('Select the link and copy it manually.');
    }
  }

  return <details className="group-share">
    <summary>Invite friends</summary>
    <div className="group-form">
      <label htmlFor="group-invite-link">Share this invite link</label>
      <input id="group-invite-link" value={link} readOnly onFocus={(event) => event.currentTarget.select()} />
      {invite.inviteExpiresAt && <p>Invite expires {formatDate(invite.inviteExpiresAt)}.</p>}
      <div className="group-actions">
        <button type="button" className="button button-primary" onClick={copy}>Copy invite link</button>
        <button type="button" className="button button-outline" disabled={busy} onClick={onRevoke}>Revoke invite</button>
      </div>
      {copyStatus && <p role="status">{copyStatus}</p>}
    </div>
  </details>;
}

function GroupItems({ group, busy, editable, onEdit, onRemove }) {
  if (!group.items.length) return <p className="group-cart-empty">The group cart is empty. Add a dish to get started.</p>;

  return <ul className="group-items">
    {group.items.map((item) => {
      const mine = item.memberUserId === group.currentUserId;
      const name = item.name ?? item.dishId;
      return <li key={`${item.memberUserId}:${item.dishId}`}>
        <div><strong>{name}</strong><span>{mine ? 'Your item' : 'Group member’s item'} · Quantity {item.quantity}</span></div>
        {item.total != null && <strong>{MONEY.format(item.total)}</strong>}
        {editable && mine && <div className="group-actions">
          <button type="button" className="button button-outline" disabled={busy} aria-label={`Edit quantity for ${name}`}
            onClick={() => onEdit(item.dishId)}>Edit</button>
          <button type="button" className="button button-outline" disabled={busy} aria-label={`Remove ${name}`}
            onClick={() => onRemove(item.dishId)}>Remove</button>
        </div>}
      </li>;
    })}
  </ul>;
}

function GroupCart({ group, busy, hasPreview, onEdit, onRemove, onRefresh, onPreview }) {
  const host = group.hostUserId === group.currentUserId;
  const open = group.status === 'OPEN';
  return <section className="group-panel group-cart" aria-labelledby="group-cart-heading">
    <div className="group-panel-heading">
      <h2 id="group-cart-heading" tabIndex={-1}>Group cart</h2>
      <button type="button" className="button button-outline" disabled={busy} onClick={onRefresh}>Refresh cart</button>
    </div>
    <GroupItems group={group} busy={busy} editable={open} onEdit={onEdit} onRemove={onRemove} />
    {group.total != null && <dl className="group-metrics">
      <div><dt>Total</dt><dd>{MONEY.format(group.total)}</dd></div>
      {group.etaMinutes != null && <div><dt>Delivery estimate</dt><dd>{group.etaMinutes} min</dd></div>}
    </dl>}
    {open && !host && <p>Only the host can review and place the order.</p>}
    {open && host && !hasPreview && <button type="button" className="button button-primary"
      disabled={busy || !group.items.length} onClick={onPreview}>Preview group order</button>}
  </section>;
}

function GroupReview({ review, active, busy, onConfirm, onDecline }) {
  const heading = useRef(null);
  useEffect(() => {
    if (active) heading.current?.focus({ preventScroll: true });
  }, [active]);

  const { group } = review;
  const delivery = group.deliveryLocation;
  return <div className="group-confirmation" role="region" aria-labelledby={`group-review-${review.messageId}`}>
    <h3 id={`group-review-${review.messageId}`} tabIndex={-1} ref={heading}>
      {review.reconfirm ? 'Confirm the group order again' : 'Review the group order'}
    </h3>
    <ul className="group-preview-items">
      {group.items.map((item) => <li key={`${item.memberUserId}:${item.dishId}`}>
        <span>{item.quantity} × {item.name ?? item.dishId}</span>
        {item.total != null && <strong>{MONEY.format(item.total)}</strong>}
      </li>)}
    </ul>
    <dl className="group-metrics">
      {group.total != null && <div><dt>Total</dt><dd>{MONEY.format(group.total)}</dd></div>}
      <div><dt>Delivery estimate</dt><dd>{group.etaMinutes != null ? `${group.etaMinutes} min` : 'Unavailable'}</dd></div>
    </dl>
    <p className="group-delivery"><strong>{delivery?.label ?? 'Host’s delivery location'}</strong>
      {delivery?.addressText ? ` · ${delivery.addressText}` : ''}{delivery?.city ? ` · ${delivery.city}` : ''}</p>
    {active ? <>
      <p>{review.reconfirm ? 'This order is above ₹2,000 and needs a second confirmation. Place it now?' :
        review.requiresReconfirmation ? 'This total is above ₹2,000. Twiggy will ask you to confirm again. Continue?' :
          'Would you like to place this group order?'}</p>
      <p>Confirmation expires {formatDate(review.expiresAt)}.</p>
      <div className="group-actions">
        <button type="button" className="button button-primary" disabled={busy} onClick={onConfirm}>
          {review.reconfirm ? 'Yes, confirm again' : 'Yes, place order'}
        </button>
        <button type="button" className="button button-outline" disabled={busy} onClick={onDecline}>No, keep cart</button>
      </div>
    </> : <p>Review closed</p>}
  </div>;
}

function MentionText({ text, members }) {
  const names = ['Genie', ...members.map((member) => member.displayName)]
    .sort((left, right) => right.length - left.length)
    .map((name) => name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  const mention = new RegExp(`(?<![\\p{L}\\p{N}_@])(@(?:${names.join('|')}))(?![\\p{L}\\p{N}_])`, 'giu');
  return <p>{text.split(mention).map((part, index) => index % 2
    ? <mark className="group-mention" key={index}>{part}</mark> : part)}</p>;
}

function GroupSuggestionMessage({ message, members, group, menu, busy, addedDishes, onAdd }) {
  const canAdd = group.status === 'OPEN' && message.recipientId === group.currentUserId;
  const dishes = group.status === 'OPEN' && menu && menu.open !== false && message.suggestedDishIds?.length
    ? groupSuggestionChoices(message.suggestedDishIds, menu.dishes) : [];
  function confirm(dishId, name) {
    const added = addedDishes.has(`${message.id}:${dishId}`);
    return <button className="button button-outline" type="button" disabled={busy || added || menu?.open === false}
      aria-label={name ? (added ? `${name} added to my items` : `Yes, add ${name} to my items`) : undefined}
      onClick={() => onAdd(message.id, dishId)}>{added ? 'Added to my items' : 'Yes, add to my items'}</button>;
  }

  return <>
    <MentionText text={dishes.length ? message.text.split('\n', 1)[0] : message.text} members={members} />
    {canAdd && message.suggestedDishId &&
      <div className="group-add-suggestion">{confirm(message.suggestedDishId)}</div>}
    {dishes.length > 0 && <ul className="group-suggestions" aria-label="Suggested dishes">
      {dishes.map((dish) => <li key={dish.dishId}>
        <div>
          <strong>{dish.name} · {MONEY.format(dish.price)}</strong>
          <span>{[DIET_LABELS[dish.vegType], dish.allergenCodes?.length && `Contains ${dish.allergenCodes.join(', ')}`]
            .filter(Boolean).join(' · ')}</span>
        </div>
        {canAdd && confirm(dish.dishId, dish.name)}
      </li>)}
    </ul>}
  </>;
}

function GroupConversation({
  group, host, messages, members, connection, preview, busy, suggestedItemsAdded,
  onAddSuggestion, onConfirm, onDecline, onStartOver, menu, children,
}) {
  const log = useRef(null);
  const follow = useRef(true);
  const itemCount = group.items.reduce((total, item) => total + item.quantity, 0);
  useEffect(() => {
    const conversation = log.current;
    if (conversation && (follow.current || preview)) conversation.scrollTop = conversation.scrollHeight;
  }, [menu, messages, preview]);

  return <section className="group-panel group-chat" aria-labelledby="group-chat-heading">
    <header className="group-chat-heading">
      <div>
        <h1 id="group-chat-heading">{group.restaurantName ?? group.restaurantId} group order</h1>
        <p>{group.memberCount} {group.memberCount === 1 ? 'member' : 'members'} · {host ? 'You’re hosting' : 'You’re a guest'}
          {group.status === 'ORDERED' ? ' · Order placed' : ''}</p>
        <p className={`group-chat-connection${connection === 'live' ? ' group-chat-connected' : ''}`}>
          {CONNECTION_LABELS[connection]}
        </p>
        {!host && group.deliveryLocation && <p>Host’s delivery location{group.deliveryLocation.city ? ` · ${group.deliveryLocation.city}` : ''}</p>}
      </div>
      <div className="group-actions">
        <button type="button" className="button button-outline" disabled={busy} onClick={onStartOver}>Create or join another group</button>
        <a className="button button-outline group-mobile-cart" href="#group-cart-heading" onClick={(event) => {
          event.preventDefault();
          document.getElementById('group-cart-heading')?.focus();
        }}>Cart ({itemCount})</a>
      </div>
    </header>
    <div className="group-conversation" ref={log} role="log" tabIndex={0} aria-label="Group activity" aria-live="polite"
      onScroll={({ currentTarget }) => {
        follow.current = currentTarget.scrollHeight - currentTarget.scrollTop - currentTarget.clientHeight < 100;
      }}>
      {messages.map((message) => {
        const genie = message.shared ? message.kind === 'GENIE' : message.role !== 'user';
        const own = message.shared ? message.senderId === group.currentUserId : message.role === 'user';
        const author = own ? 'You' : (message.senderName ?? 'Genie');
        return <div key={`${message.shared ? 'shared' : 'local'}-${message.id}`}
          className={`group-message group-message-${own ? 'user' : genie ? 'genie' : 'member'}`}>
          <div className="group-message-heading"><ChatAvatar genie={genie} /><span>{author}</span></div>
          {message.review ? <GroupReview review={message.review} active={preview?.messageId === message.id} busy={busy}
            onConfirm={onConfirm} onDecline={onDecline} /> : message.shared && genie ?
            <GroupSuggestionMessage message={message} members={members} group={group} menu={menu} busy={busy}
              addedDishes={suggestedItemsAdded} onAdd={onAddSuggestion} /> :
            <MentionText text={message.text} members={members} />}
        </div>;
      })}
    </div>
    {children && <div className="group-composer">{children}</div>}
  </section>;
}

function GroupIntro() {
  return <header className="group-intro">
    <h1>Group orders</h1>
    <p>Order together from one restaurant. Everyone picks their own dishes and the host places the order.</p>
  </header>;
}

function groupMessage(previous, next) {
  if (previous.status !== next.status && next.status === 'ORDERED') return 'The group order was placed.';
  if (previous.revision !== next.revision || previous.total !== next.total) return 'The shared cart changed. The latest items and total are in the group cart.';
  if (previous.memberCount !== next.memberCount) return `The group now has ${next.memberCount} members.`;
  if (previous.etaMinutes !== next.etaMinutes) return 'The delivery estimate changed.';
  return null;
}

function SignedInGroupOrder({ token, onUnauthorized, renderComposer }) {
  const [group, setGroup] = useState(null);
  const [invite, setInvite] = useState(null);
  const [selectedDish, setSelectedDish] = useState('');
  const [preview, setPreview] = useState(null);
  const [messages, setMessages] = useState([]);
  const [suggestedItemsAdded, setSuggestedItemsAdded] = useState(() => new Set());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const request = useRef(null);
  const backgroundRequest = useRef(null);
  const selection = useRef(null);
  const messageId = useRef(0);
  const groupId = group?.groupId;
  const { messages: sharedMessages, connection, sendMessage } = useSharedGroupChat(token, groupId, onUnauthorized);
  const conversation = useMemo(() => [
    ...sharedMessages.map((message) => ({ ...message, shared: true, time: Date.parse(message.createdAt) })),
    ...messages,
  ].sort((left, right) => left.time - right.time), [messages, sharedMessages]);
  const loadMembers = useCallback((signal) => groupApi.chatMembers(token, groupId, signal), [token, groupId, group?.memberCount]);
  const { data: memberNames } = useGroupData(groupId ? loadMembers : null, onUnauthorized);
  const members = memberNames ?? [];
  const open = group?.status === 'OPEN';
  const host = group && group.hostUserId === group.currentUserId;
  const restaurantId = open ? group.restaurantId : null;
  const loadMenu = useCallback((signal) => groupApi.menu(token, restaurantId, signal), [token, restaurantId]);
  const { data: menu, error: menuError, retry: retryMenu } = useGroupData(restaurantId ? loadMenu : null, onUnauthorized);

  const postMessage = useCallback((text, role = 'assistant') => {
    const id = ++messageId.current;
    const time = Date.now();
    setMessages((previous) => [...previous, { id, role, text, time }]);
  }, []);

  function postReview(data) {
    const id = ++messageId.current;
    const review = { ...data, messageId: id };
    setPreview(review);
    const time = Date.now();
    setMessages((previous) => [...previous, { id, role: 'assistant', review, time }]);
  }

  const run = useCallback(async (action, inChat = false) => {
    if (request.current) return false;
    backgroundRequest.current?.abort();
    const controller = new AbortController();
    request.current = controller;
    setBusy(true);
    setError('');
    try {
      await action(controller.signal);
      return !controller.signal.aborted;
    } catch (failure) {
      if (controller.signal.aborted) return false;
      if (failure.status === 401) onUnauthorized();
      else if (inChat) postMessage(failure.message);
      else setError(failure.message);
      return false;
    } finally {
      if (request.current === controller) {
        request.current = null;
        setBusy(false);
      }
    }
  }, [onUnauthorized, postMessage]);

  useEffect(() => {
    const groupId = fragment().get('group');
    if (UUID_PATTERN.test(groupId ?? '')) {
      run(async (signal) => {
        const data = await groupApi.view(token, groupId, signal);
        if (signal.aborted) return;
        setGroup(data);
        postMessage(data.status === 'ORDERED' ? 'The group order was placed.' : 'Welcome back. You can check the latest group cart here.');
      });
    }
    return () => {
      request.current?.abort();
      request.current = null;
    };
  }, [postMessage, run, token]);

  useEffect(() => {
    if (!open || preview) return;
    const interval = window.setInterval(async () => {
      if (document.visibilityState !== 'visible' || request.current || backgroundRequest.current) return;
      const controller = new AbortController();
      backgroundRequest.current = controller;
      try {
        const data = await groupApi.view(token, group.groupId, controller.signal);
        if (controller.signal.aborted) return;
        const message = groupMessage(group, data);
        if (!message) return;
        setGroup(data);
        postMessage(message);
      } catch {
        // The explicit refresh control reports errors and handles expired sessions.
      } finally {
        if (backgroundRequest.current === controller) backgroundRequest.current = null;
      }
    }, 8000);
    return () => {
      window.clearInterval(interval);
      backgroundRequest.current?.abort();
      backgroundRequest.current = null;
    };
  }, [group, open, postMessage, preview, token]);

  function enter(nextGroup, welcome) {
    setGroup(nextGroup);
    rememberGroup(nextGroup.groupId);
    postMessage(welcome);
  }

  function create(body) {
    return run(async (signal) => {
      const data = await groupApi.create(token, body, signal);
      if (signal.aborted) return;
      enter(data.group, 'Group created. Share your invite and add dishes when you’re ready.');
      setInvite({ inviteToken: data.inviteToken, inviteExpiresAt: data.inviteExpiresAt });
    });
  }

  function join(code) {
    return run(async (signal) => {
      const data = await groupApi.join(token, code, signal);
      if (signal.aborted) return;
      enter(data, 'You joined the group. Browse the menu and pick your dishes. The host will review and place the order.');
    });
  }

  function changeCart(action, describeChange) {
    return run(async (signal) => {
      const data = await action(signal);
      if (signal.aborted) return;
      setGroup(data);
      if (preview && (data.revision !== preview.group.revision || data.status !== 'OPEN'
          || data.total !== preview.group.total || data.etaMinutes !== preview.group.etaMinutes)) {
        setPreview(null);
        postMessage('The cart changed. Open a new review before placing the order.');
      }
      postMessage(describeChange(data));
    }, true);
  }

  function ownItem(dishId, current = group) {
    return current.items.find((item) => item.dishId === dishId && item.memberUserId === current.currentUserId);
  }

  function setLine(dishId, quantity) {
    const previous = ownItem(dishId);
    return changeCart((signal) => groupApi.setItem(token, group.groupId, dishId, quantity, signal), (next) => {
      const item = ownItem(dishId, next);
      const name = item?.name ?? menu?.dishes.find((dish) => dish.dishId === dishId)?.name ?? dishId;
      return previous ? `Set ${name} to ${item?.quantity ?? quantity} in your cart.` :
        `Added ${item?.quantity ?? quantity} × ${name} to the group cart.`;
    });
  }

  function removeLine(dishId) {
    const name = ownItem(dishId)?.name ?? dishId;
    return changeCart((signal) => groupApi.removeItem(token, group.groupId, dishId, signal), () => `Removed ${name} from your cart.`);
  }

  async function addSuggestion(messageId, dishId) {
    const choiceKey = `${messageId}:${dishId}`;
    if (suggestedItemsAdded.has(choiceKey)) return;
    const quantity = (ownItem(dishId)?.quantity ?? 0) + 1;
    if (quantity > INTEGER_LIMIT) {
      postMessage('You have reached the quantity limit for this dish.');
      return;
    }
    if (await setLine(dishId, quantity)) {
      setSuggestedItemsAdded((previous) => new Set([...previous, choiceKey]));
    }
  }

  function refreshCart() {
    return changeCart((signal) => groupApi.view(token, group.groupId, signal), (next) =>
      groupMessage(group, next) ?? 'Group cart refreshed.');
  }

  function openMenu() {
    if (!selection.current) return;
    selection.current.open = true;
    selection.current.querySelector('select')?.focus();
  }

  function review() {
    return run(async (signal) => {
      if (!host || !open) throw new Error('Only the host can review an open group order.');
      if (!group.items.length) throw new Error('Add a dish to the group cart first.');
      const data = await groupApi.preview(token, group.groupId, signal);
      if (signal.aborted) return;
      setGroup(data.group);
      postReview(data);
    }, true);
  }

  function confirm() {
    return run(async (signal) => {
      if (!host || !open || !preview || preview.group.revision !== group.revision || !(Date.parse(preview.expiresAt) > Date.now())) {
        setPreview(null);
        throw new Error('This confirmation expired or changed. Preview the group order again.');
      }
      try {
        const data = await groupApi.checkout(token, preview.confirmationId, signal);
        if (signal.aborted) return;
        setGroup((previous) => ({ ...previous, status: 'ORDERED' }));
        setInvite(null);
        setPreview(null);
        postMessage(data.orderId ? `Group order placed. Order ID ${data.orderId}.` : 'Group order placed.');
      } catch (failure) {
        if (signal.aborted) return;
        const { code, confirmationId, expiresAt } = failure.data ?? {};
        if (code === 'RECONFIRM_REQUIRED' && UUID_PATTERN.test(confirmationId ?? '') && Date.parse(expiresAt) > Date.now()) {
          postReview({ ...preview, confirmationId, expiresAt, reconfirm: true });
          return;
        }
        setPreview(null);
        throw failure;
      }
    }, true);
  }

  function decline() {
    if (request.current || !preview) return;
    setPreview(null);
    postMessage('Review closed. The dishes are still in the group cart.');
  }

  function startOver() {
    setGroup(null);
    setSelectedDish('');
    setInvite(null);
    setPreview(null);
    setMessages([]);
    setSuggestedItemsAdded(new Set());
    setError('');
    rememberGroup(null);
  }

  return <>
    {!group && <GroupIntro />}
    {error && <p className="group-notice group-error" role="alert">{error}</p>}
    {!group ? busy && fragment().has('group') ? <p className="group-notice" role="status">Loading the shared cart…</p> :
      <StartGroup token={token} busy={busy} onCreate={create} onJoin={join} onUnauthorized={onUnauthorized} /> : (
      <div className="group-workspace">
        <GroupConversation group={group} host={host} messages={conversation} members={members} connection={connection}
          menu={menu}
          preview={host ? preview : null} busy={busy} onStartOver={startOver}
          suggestedItemsAdded={suggestedItemsAdded} onAddSuggestion={addSuggestion}
          onConfirm={() => { postMessage(preview?.reconfirm ? 'Yes, I confirm again.' : 'Yes, place the order.', 'user'); void confirm(); }}
          onDecline={() => { postMessage('No, keep the cart.', 'user'); decline(); }}>
          {open && <>
            <GroupDishes menu={menu} error={menuError} retry={retryMenu} group={group} busy={busy} selectedDish={selectedDish}
              setSelectedDish={setSelectedDish} onSave={setLine} disclosure={selection} />
            {invite && <InvitePanel invite={invite} busy={busy} onRevoke={() => run(async (signal) => {
              await groupApi.revokeInvite(token, group.groupId, signal);
              if (signal.aborted) return;
              setInvite(null);
              postMessage('Invite revoked. Existing members can still use the group cart.');
            }, true)} />}
            {renderComposer?.({ group, menu, busy, hasPreview: Boolean(preview), setLine, removeLine, members,
              requestPreview: review, confirmPreview: confirm, declinePreview: decline, refreshCart, openMenu, postMessage,
              sendMessage: (text) => run((signal) => sendMessage(text, signal), true) })}
          </>}
        </GroupConversation>
        <GroupCart group={group} busy={busy} hasPreview={Boolean(preview)}
          onEdit={(dishId) => { setSelectedDish(dishId); openMenu(); }} onRemove={removeLine}
          onRefresh={refreshCart} onPreview={review} />
      </div>
    )}
  </>;
}

export function GroupOrder({ token, onSignIn, onUnauthorized, renderComposer }) {
  return <main className="workspace group-page" id="group-order-main">
    {token ? <SignedInGroupOrder key={token} token={token} onUnauthorized={onUnauthorized} renderComposer={renderComposer} /> :
      <>
        <GroupIntro />
        <section className="group-panel">
          <h2>{fragment().has('invite') ? 'You’re invited to a group order' : 'Start or join a group'}</h2>
          <p>Sign in to access the shared cart and add dishes.</p>
          <button type="button" className="button button-primary" onClick={onSignIn}>Sign in</button>
        </section>
      </>}
  </main>;
}
