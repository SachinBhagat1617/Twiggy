import { useEffect, useRef, useState } from 'react';
import { ChatAvatar } from './ChatAvatar.jsx';
import { ChatWelcome } from './ChatWelcome.jsx';
import { CheckoutConfirmation } from './CheckoutConfirmation.jsx';
import { DishCatalogue } from './DishCatalogue.jsx';
import { Icon } from './Icon.jsx';
import { OrderProgress } from './Orders.jsx';
import { ProfileConfirmation } from './ProfileConfirmation.jsx';
import { WeatherChip } from './WeatherChip.jsx';

const MAX_SELECTED_DISHES = 12;
const rupees = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', minimumFractionDigits: 0, maximumFractionDigits: 2,
});

const toolNames = {
  search_restaurants: 'Search restaurants',
  get_menu: 'Read menu',
  add_to_cart: 'Update cart',
  replace_cart: 'Replace cart',
  clear_cart: 'Clear cart',
  set_eta_limit: 'Update delivery time limit',
  view_cart: 'View cart',
  get_local_weather: 'Fetch current weather',
  recommend_dishes: 'Personalize suggestions',
  show_dishes: 'Show dishes',
  preview_order: 'Preview order',
  place_order: 'Place order',
  track_order: 'Track order',
  cancel_order: 'Cancel order',
};

export function Chat({
  turns, draft, onDraft, onSend, input, replying, confirmation, onNewChat, token, welcomeVersion, onUnauthorized,
  voice, onMicrophone, responseLanguage, onResponseLanguage, cart, onAddSelection,
  profileConfirmation, cartReplacement, onCartReplacementDecision,
  orderCancellation, onRequestOrderCancellation, onOrderCancellationDecision,
}) {
  const conversation = useRef(null);
  const followReply = useRef(true);
  const lastTurnId = useRef(null);
  const latestOrderTurn = turns.findLast((turn) => turn.order)?.id;
  const [selectedDishes, setSelectedDishes] = useState([]);
  const [selectionMessage, setSelectionMessage] = useState('');
  const [showJump, setShowJump] = useState(false);
  const cartCount = cart?.items?.reduce((count, item) => count + (Number(item.quantity) || 0), 0) ?? 0;
  const selectedDishIds = new Set(selectedDishes.map((dish) => dish.dishId));
  const selectionRestaurant = selectedDishes[0];

  useEffect(() => {
    setSelectedDishes([]);
    setSelectionMessage('');
  }, [welcomeVersion, token]);

  useEffect(() => {
    const panel = conversation.current;
    const currentTurnId = turns.at(-1)?.id ?? null;
    if (lastTurnId.current !== currentTurnId) followReply.current = true;
    lastTurnId.current = currentTurnId;
    if (followReply.current) {
      panel.scrollTop = turns.length ? panel.scrollHeight : 0;
      setShowJump(false);
    }
  }, [turns, replying]);

  function jumpToLatest() {
    const panel = conversation.current;
    followReply.current = true;
    panel.scrollTop = panel.scrollHeight;
    panel.focus({ preventScroll: true });
    setShowJump(false);
  }

  function fillDraft(message) {
    onDraft(message);
    input.current?.focus();
  }

  function toggleDish(dish) {
    if (selectedDishIds.has(dish.dishId)) {
      setSelectedDishes(selectedDishes.filter((selected) => selected.dishId !== dish.dishId));
      setSelectionMessage('');
      return;
    }
    if (selectionRestaurant && selectionRestaurant.restaurantId !== dish.restaurantId) {
      setSelectionMessage(`Keep your selection from ${selectionRestaurant.restaurantName}, or clear it to pick dishes from ${dish.restaurantName}.`);
      return;
    }
    if (selectedDishes.length >= MAX_SELECTED_DISHES) {
      setSelectionMessage(`Select up to ${MAX_SELECTED_DISHES} dishes at a time.`);
      return;
    }
    setSelectedDishes([...selectedDishes, dish]);
    setSelectionMessage('');
  }

  function clearSelection() {
    setSelectedDishes([]);
    setSelectionMessage('');
  }

  function addSelection() {
    if (onAddSelection(selectedDishes)) clearSelection();
  }

  return (
    <section className="chat" aria-labelledby="chat-title">
      <div className="panel-heading chat-heading">
        <div className="chat-heading-name">
          <span className="chat-heading-icon"><Icon name="sparkles" size={23} /></span>
          <h1 id="chat-title">Chat with Genie</h1>
        </div>
        <div className="chat-heading-actions">
          {token && <WeatherChip key={welcomeVersion} token={token} onUnauthorized={onUnauthorized} />}
          {token && <a className="button button-outline mobile-cart-link" href="#cart-title">
            <Icon name="bag" size={16} /> Cart ({cartCount})
          </a>}
          {onNewChat && (
            <button className="button button-outline" type="button" disabled={replying} onClick={onNewChat}>
              <Icon name="plus" size={17} /> New chat
            </button>
          )}
        </div>
      </div>
      <div className="conversation-frame">
        <div className="conversation" ref={conversation} tabIndex={0} aria-label="Conversation" onScroll={(event) => {
          const panel = event.currentTarget;
          followReply.current = panel.scrollHeight - panel.scrollTop - panel.clientHeight < 80;
          setShowJump(!followReply.current);
        }}>
          {turns.length === 0 && (
            <ChatWelcome key={welcomeVersion} token={token} onUnauthorized={onUnauthorized} onPrompt={fillDraft} />
          )}
          <div className="messages">{turns.map((turn, index) => (
            <Turn key={turn.id} turn={turn} voice={voice} complete={!replying || index < turns.length - 1}
              token={token} onUnauthorized={onUnauthorized} trackLive={turn.id === latestOrderTurn}
              onRequestOrderCancellation={onRequestOrderCancellation} cancellationRequestPending={replying}
              onToggleDish={toggleDish} selectedDishIds={selectedDishIds} choosingDisabled={replying} />
          ))}</div>
        </div>
        {turns.length > 0 && showJump && (
          <button className="button button-outline jump-to-latest" type="button" onClick={jumpToLatest}>
            <Icon name="arrowDown" size={16} /> Jump to latest
          </button>
        )}
      </div>
      <div className="composer-area">
        {confirmation && (
          <CheckoutConfirmation key={confirmation.id} value={confirmation} cart={cart} replying={replying} onReply={onSend} />
        )}
        {profileConfirmation && (
          <ProfileConfirmation key={profileConfirmation.id} value={profileConfirmation} replying={replying} onReply={onSend} />
        )}
        {cartReplacement && (
          <CartReplacement key={cartReplacement.proof} value={cartReplacement} replying={replying}
            onDecision={onCartReplacementDecision} />
        )}
        {orderCancellation && (
          <OrderCancellation key={orderCancellation.proof} value={orderCancellation} replying={replying}
            onDecision={onOrderCancellationDecision} />
        )}
        <div className="catalogue-selection-region">
          {selectionRestaurant && (
            <div className="catalogue-selection">
              <div className="catalogue-selection-copy" role="status">
                <strong>
                  {selectedDishes.length} {selectedDishes.length === 1 ? 'dish' : 'dishes'} selected
                </strong>
                <span>{selectionRestaurant.restaurantName} · {selectedDishes.map((dish) => dish.name).join(', ')}</span>
              </div>
              <div className="catalogue-selection-actions">
                <button className="button button-outline" type="button" onClick={clearSelection}>
                  Clear selection
                </button>
                <button className="button button-primary" type="button" onClick={addSelection} disabled={replying}>
                  <Icon name="cart" size={17} /> Add to cart
                </button>
              </div>
            </div>
          )}
          <p className="catalogue-selection-message" role="status">{selectionMessage}</p>
        </div>
        <div className="voice-controls">
          <button className="button button-outline mic-button" type="button"
            disabled={replying || Boolean(token && !voice.canDictate)}
            aria-label={voice.listening ? 'Stop microphone' : 'Microphone for voice chat'}
            aria-pressed={voice.listening} onClick={onMicrophone}>
            <Icon name={voice.listening ? 'stop' : 'mic'} size={17} /> {voice.listening ? 'Stop mic' : 'Mic'}
          </button>
          {token && (
            <label className="voice-language">
              <span>Chat language</span>
              <select value={responseLanguage} disabled={replying || voice.listening}
                onChange={(event) => onResponseLanguage(event.target.value)}>
                <option value="">Auto</option>
                <option value="hi-IN">Hinglish</option>
                <option value="en-IN">English (India)</option>
              </select>
            </label>
          )}
          <p className="voice-notice" role="status">
            {voice.notice || (token && !voice.canDictate ? 'Voice input is unavailable in this browser.' : '')}
          </p>
        </div>
        <form className="composer" onSubmit={(event) => {
          event.preventDefault();
          void onSend(draft);
        }}>
          <label className="sr-only" htmlFor="chat-input">Message for Genie</label>
          <textarea id="chat-input" ref={input} rows={2} maxLength={2000} value={draft}
            placeholder="Ask Genie to find or order food…" readOnly={replying} required
            onChange={(event) => onDraft(event.target.value)} onKeyDown={(event) => {
              if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
                event.preventDefault();
                event.currentTarget.form.requestSubmit();
              }
            }} />
          <button className="button button-primary send-button" type="submit" disabled={replying || !draft.trim()}>
            Send <Icon name="send" size={17} />
          </button>
        </form>
      </div>
    </section>
  );
}

function inlineEmphasis(text) {
  return text.split(/\*\*([^*\n]+)\*\*/g)
    .map((part, index) => index % 2 ? <strong key={index}>{part}</strong> : part);
}

function AnswerText({ text }) {
  const blocks = [];
  let previous = null;
  for (const line of text.split('\n')) {
    if (!line.trim()) {
      previous = null;
      continue;
    }
    const bullet = /^\s*[-*•]\s+(.+)$/.exec(line);
    const number = /^\s*\d+[.)]\s+(.+)$/.exec(line);
    const type = bullet ? 'ul' : number ? 'ol' : 'p';
    const content = (bullet || number)?.[1] ?? line;
    if (previous?.type === type) previous.lines.push(content);
    else {
      previous = { type, lines: [content] };
      blocks.push(previous);
    }
  }
  return <div className="answer-bubble">{blocks.map(({ type: Element, lines }, index) => (
    <Element key={index} className={Element === 'p' ? 'message-body' : 'message-list'}>
      {Element === 'p' ? inlineEmphasis(lines.join('\n')) : lines.map((line, position) => (
        <li key={position}>{inlineEmphasis(line)}</li>
      ))}
    </Element>
  ))}</div>;
}

function Turn({
  turn, voice, complete, onToggleDish, selectedDishIds, choosingDisabled, token, onUnauthorized, trackLive,
  onRequestOrderCancellation, cancellationRequestPending,
}) {
  const hasDishes = turn.dishes.length > 0;
  const spokenText = turn.text.trim().replace(/\*\*([^*\n]+)\*\*/g, '$1')
    || turn.dishes.map((dish) => `${dish.name} from ${dish.restaurantName}.`).join(' ');
  const canPlay = voice.canReadAloud && complete && spokenText && !turn.error;
  const runningTool = turn.tools.find((tool) => tool.status === 'Running');
  let progress = '';
  if (!complete && !turn.error) {
    if (runningTool) progress = `${toolNames[runningTool.name] || 'Running Twiggy tool'}…`;
    else if (turn.replyStatus === 'writing') progress = 'Writing your reply…';
    else if (turn.replyStatus === 'thinking' || !turn.text) progress = 'Working on your request…';
  }
  return (
    <>
      {turn.message && (
        <article className="message message-user">
          <div className="chat-user-label"><span className="message-label">You</span><ChatAvatar /></div>
          <p className="message-body">{turn.message}</p>
        </article>
      )}
      <article className={`message message-assistant${hasDishes ? ' message-with-catalogue' : ''}`}>
        <div className="assistant-label">
          <ChatAvatar genie />
          <span className="message-label">Genie</span>
          {canPlay && (
            <button className="button button-outline reply-voice-button" type="button" disabled={voice.listening}
              onClick={() => voice.toggleReply({ ...turn, text: spokenText })}>
              <Icon name={voice.speakingTurn === turn.id ? 'stop' : 'volume'} size={15} />
              {voice.speakingTurn === turn.id ? 'Stop reading' : 'Read aloud'}
            </button>
          )}
        </div>
        {turn.text && <AnswerText text={turn.text} />}
        {progress && (
          <div className="reply-progress" role="status">
            <span className="reply-wait" aria-hidden="true"><span /><span /><span /></span>
            {progress}
          </div>
        )}
        {turn.order && token && <OrderProgress key={turn.order.orderId} initial={turn.order} token={token}
          onUnauthorized={onUnauthorized} live={trackLive} compact onRequestCancellation={onRequestOrderCancellation}
          cancellationRequestPending={cancellationRequestPending} />}
        {hasDishes && <DishCatalogue dishes={turn.dishes} onToggleDish={onToggleDish} selectedDishIds={selectedDishIds}
          disabled={choosingDisabled} />}
        {turn.error && <p className="message-body message-error" role="alert">{turn.error}</p>}
        {turn.tools.length > 0 && (
          <details className="tool-activity">
            <summary className="tool-activity-summary">
              <Icon name="plug" size={15} />
              Tool activity
              <span className="tool-state">{turn.tools.length} {turn.tools.length === 1 ? 'step' : 'steps'}</span>
              <Icon name="chevronDown" size={14} className="tool-chevron" />
            </summary>
            <ul className="tool-activity-list">
              {turn.tools.map((tool) => (
                <li key={tool.id}>
                  <span>{toolNames[tool.name] || 'Twiggy tool'}</span>
                  <span className="tool-state" data-state={tool.status}>
                    <Icon name={tool.status === 'Done' ? 'check' : tool.status === 'Running' ? 'clock' : 'info'} size={15} />
                    {tool.status}
                  </span>
                </li>
              ))}
            </ul>
          </details>
        )}
      </article>
    </>
  );
}

function OrderCancellation({ value, replying, onDecision }) {
  const expiry = Date.parse(value.expiresAt);
  const isExpired = () => !Number.isFinite(expiry) || expiry <= Date.now();
  const [expired, setExpired] = useState(isExpired);
  const total = Number.isFinite(value.total) ? rupees.format(value.total) : 'Total unavailable';

  useEffect(() => {
    const remaining = expiry - Date.now();
    if (!Number.isFinite(remaining) || remaining <= 0) return;
    const timeout = window.setTimeout(() => setExpired(true), remaining);
    return () => window.clearTimeout(timeout);
  }, [expiry]);

  return (
    <div className="confirmation" role="group" aria-label="Cancel this order?" aria-live="polite">
      <div>
        <strong>Cancel this order?</strong>
        <p>{value.restaurantName} · {total}</p>
        {value.dishes?.length > 0 && (
          <p>{value.dishes.map(({ name, quantity }) => `${quantity} × ${name}`).join(', ')}</p>
        )}
        {expired && <p>This request expired. Ask Genie to cancel the order again.</p>}
      </div>
      <div className="confirmation-actions">
        <button className="button button-outline" type="button" disabled={replying} onClick={() => onDecision('decline')}>
          Keep order
        </button>
        <button className="button button-primary" type="button" disabled={replying || expired}
          onClick={() => { if (!isExpired()) onDecision('approve'); }}>
          Confirm cancellation
        </button>
      </div>
    </div>
  );
}

function CartReplacement({ value, replying, onDecision }) {
  const expiry = Date.parse(value.expiresAt);
  const [expired, setExpired] = useState(() => !Number.isFinite(expiry) || expiry <= Date.now());

  useEffect(() => {
    const remaining = expiry - Date.now();
    if (!Number.isFinite(remaining) || remaining <= 0) return;
    const timeout = window.setTimeout(() => setExpired(true), remaining);
    return () => window.clearTimeout(timeout);
  }, [expiry]);

  function approve() {
    if (Number.isFinite(expiry) && expiry > Date.now()) onDecision('approve');
  }

  return (
    <div className="confirmation" role="group" aria-label="Replace cart?" aria-live="polite">
      <div>
        <strong>Replace cart?</strong>
        <p>This will remove the dishes from {value.fromRestaurant} and add these from {value.toRestaurant}.</p>
        <p>{value.dishes.map(({ name, quantity }) => `${quantity} × ${name}`).join(', ')}</p>
        {expired && <p>This preview expired. Select the dishes again to review the change.</p>}
      </div>
      <div className="confirmation-actions">
        <button className="button button-outline" type="button" disabled={replying} onClick={() => onDecision('decline')}>
          Keep current cart
        </button>
        <button className="button button-primary" type="button" disabled={replying || expired} onClick={approve}>
          Replace cart
        </button>
      </div>
    </div>
  );
}

