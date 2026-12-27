import { useCallback, useEffect, useRef, useState } from 'react';
import { AccountDialog } from './AccountDialog.jsx';
import { AssistantConnection } from './AssistantConnection.jsx';
import { Cart } from './Cart.jsx';
import { Chat } from './Chat.jsx';
import { Explore } from './Explore.jsx';
import { GroupChatComposer } from './GroupChatComposer.jsx';
import { GroupOrder } from './GroupOrder.jsx';
import { Icon } from './Icon.jsx';
import { Orders } from './Orders.jsx';
import { PreferencesDialog } from './PreferencesDialog.jsx';
import { loadCart, streamChat } from './api.js';
import { catalogueDishes } from './catalogue.js';
import { DEFAULT_VOICE_LANGUAGE, useChatVoice } from './useChatVoice.js';

const STORAGE_KEY = 'twiggy.genie.token';
const EXPIRED_SESSION = 'Your session has expired. Sign in again.';
const HOME_PATH = '/genie/';
const CONNECT_PATH = '/genie/connect';
const GROUP_PATH = '/genie/group-order';
const EXPLORE_PATH = '/genie/explore';
const ORDERS_PATH = '/genie/my-orders';

function currentPage() {
  return window.location.pathname.replace(/\/$/, '');
}

function selectionLimits(items) {
  const limits = {};
  const allergens = new Set();
  for (const { cartLimits } of items) {
    if (!cartLimits) continue;
    for (const field of ['budgetCap', 'maxEtaMinutes']) {
      const value = Number(cartLimits[field]);
      if (cartLimits[field] != null && Number.isFinite(value) && value >= 0) {
        limits[field] = Math.min(limits[field] ?? value, value);
      }
    }
    for (const allergen of cartLimits.excludeAllergens ?? []) {
      allergens.add(allergen);
    }
  }
  if (allergens.size) limits.excludeAllergens = [...allergens];
  return limits;
}

function readToken() {
  try { return sessionStorage.getItem(STORAGE_KEY) || ''; }
  catch { return ''; }
}

function saveToken(token) {
  try {
    if (token) sessionStorage.setItem(STORAGE_KEY, token);
    else sessionStorage.removeItem(STORAGE_KEY);
  } catch {
    // Sign-in state still works for this page if storage is unavailable.
  }
}

export function App() {
  const [page, setPage] = useState(currentPage);
  const onConnectPage = page === CONNECT_PATH;
  const onGroupPage = page === GROUP_PATH;
  const onExplorePage = page === EXPLORE_PATH;
  const onOrdersPage = page === ORDERS_PATH;
  const onChatPage = !onConnectPage && !onGroupPage && !onExplorePage && !onOrdersPage;
  const [token, setToken] = useState(readToken);
  const [account, setAccount] = useState(null);
  const [showPreferences, setShowPreferences] = useState(false);
  const [cart, setCart] = useState(null);
  const [cartStatus, setCartStatus] = useState('');
  const [cartActionError, setCartActionError] = useState(null);
  const [draft, setDraft] = useState('');
  const [responseLanguage, setResponseLanguage] = useState('');
  const [replying, setReplying] = useState(false);
  const [turns, setTurns] = useState([]);
  const [welcomeVersion, setWelcomeVersion] = useState(0);
  const [confirmation, setConfirmation] = useState(null);
  const [profileConfirmation, setProfileConfirmation] = useState(null);
  const [cartReplacement, setCartReplacement] = useState(null);
  const [orderCancellation, setOrderCancellation] = useState(null);
  const tokenRef = useRef(token);
  const activeReply = useRef(null);
  const cartRequest = useRef(null);
  const cartVersion = useRef(0);
  const history = useRef([]);
  const conversationId = useRef(null);
  const turnId = useRef(0);
  const input = useRef(null);
  const voice = useChatVoice();
  const { resetVoice } = voice;

  useEffect(() => {
    const updatePage = () => setPage(currentPage());
    window.addEventListener('popstate', updatePage);
    return () => window.removeEventListener('popstate', updatePage);
  }, []);

  function navigate(event, path) {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    openPage(path);
  }

  function openPage(path) {
    if (window.location.pathname === path) return;
    resetVoice();
    window.history.pushState({ twiggyFromChat: onChatPage && path !== HOME_PATH }, '', path);
    setPage(currentPage());
    window.scrollTo(0, 0);
  }

  function backToChat(event) {
    if (event.button === 0 && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey
        && window.history.state?.twiggyFromChat) {
      event.preventDefault();
      window.history.back();
    } else {
      navigate(event, HOME_PATH);
    }
  }

  const resetConversation = useCallback(() => {
    resetVoice();
    activeReply.current?.abort();
    activeReply.current = null;
    conversationId.current = null;
    history.current = [];
    setTurns([]);
    setWelcomeVersion((version) => version + 1);
    setDraft('');
    setConfirmation(null);
    setProfileConfirmation(null);
    setCartReplacement(null);
    setOrderCancellation(null);
    setReplying(false);
  }, [resetVoice]);

  const signOut = useCallback(() => {
    resetConversation();
    cartRequest.current?.abort();
    tokenRef.current = '';
    saveToken('');
    setToken('');
    setResponseLanguage('');
    setShowPreferences(false);
    setCart(null);
    setCartStatus('');
    setCartActionError(null);
  }, [resetConversation]);

  const sessionExpired = useCallback(() => {
    signOut();
    setAccount({ message: EXPIRED_SESSION });
  }, [signOut]);

  const refreshCart = useCallback(async () => {
    const currentToken = tokenRef.current;
    if (!currentToken) return;
    cartRequest.current?.abort();
    const controller = new AbortController();
    cartRequest.current = controller;
    const version = cartVersion.current;
    try {
      const result = await loadCart(currentToken, controller.signal);
      if (!controller.signal.aborted && currentToken === tokenRef.current && version === cartVersion.current) {
        setCart(result);
        setCartStatus('');
      }
    } catch (error) {
      if (controller.signal.aborted || currentToken !== tokenRef.current) return;
      if (error.status === 401) {
        sessionExpired();
      } else if (version === cartVersion.current) {
        setCart(null);
        setCartStatus(error.message);
      }
    } finally {
      if (cartRequest.current === controller) cartRequest.current = null;
    }
  }, [sessionExpired]);

  useEffect(() => {
    if (token && (onChatPage || onExplorePage || showPreferences)) void refreshCart();
    return () => cartRequest.current?.abort();
  }, [token, refreshCart, onChatPage, onExplorePage, showPreferences]);

  useEffect(() => () => {
    activeReply.current?.abort();
    activeReply.current = null;
  }, []);

  function signedIn(value) {
    tokenRef.current = value;
    saveToken(value);
    setToken(value);
    setCartStatus('Loading your cart…');
    setAccount(null);
    requestAnimationFrame(() => input.current?.focus());
  }

  function newChat() {
    resetConversation();
    requestAnimationFrame(() => input.current?.focus());
  }

  function addSelection(items) {
    if (!items.length || activeReply.current) return false;
    if (!tokenRef.current) {
      setAccount({ message: 'Sign in to add dishes to your cart.' });
      return false;
    }
    const limits = selectionLimits(items);
    void send('Update my cart', { selectedDishes: {
      restaurantId: items[0].restaurantId,
      dishIds: items.map(({ dishId }) => dishId),
      ...(Object.keys(limits).length ? { limits } : {}),
    } });
    return true;
  }

  function selectExploreDish(dish) {
    if (activeReply.current) return 'Wait for Genie’s current reply before adding another dish.';
    if (addSelection([dish])) {
      openPage(HOME_PATH);
    }
    return null;
  }

  function profileSaved() {
    setConfirmation(null);
    setProfileConfirmation(null);
    setCartReplacement(null);
    setOrderCancellation(null);
    setWelcomeVersion((version) => version + 1);
    void refreshCart();
  }

  function toggleMicrophone() {
    if (!tokenRef.current) {
      setAccount({ message: 'Sign in to use the microphone.' });
      return;
    }
    voice.toggleRecording(responseLanguage || DEFAULT_VOICE_LANGUAGE, (transcript, language) => {
      setDraft((previous) => [previous.trimEnd(), transcript].filter(Boolean).join(' ').slice(0, 2000));
      setResponseLanguage(language);
      input.current?.focus();
    });
  }

  async function send(text, { cartControl, selectedDishes, cartReplacementAction, cancelOrderId, orderCancellationAction } = {}) {
    const message = text.trim();
    const explicitCancellation = Boolean(cancelOrderId || orderCancellationAction);
    const silentAction = Boolean(selectedDishes || cartReplacementAction || explicitCancellation);
    const etaChange = cartControl?.action === 'set_eta_limit';
    if (!message || activeReply.current) return;
    const currentToken = tokenRef.current;
    if (!currentToken) {
      setAccount({ message: 'Sign in to send your message.' });
      return;
    }

    resetVoice();
    const controller = new AbortController();
    activeReply.current = controller;
    conversationId.current ??= crypto.randomUUID();
    const body = {
      message,
      conversationId: conversationId.current,
      history: history.current,
      reportProgress: true,
      ...(responseLanguage ? { responseLanguage } : {}),
      ...(confirmation && !explicitCancellation && !etaChange ? { pendingConfirmation: confirmation } : {}),
      ...(profileConfirmation && !explicitCancellation ? { pendingProfileConfirmation: profileConfirmation } : {}),
      ...(cartReplacement && !selectedDishes && !cartControl && !explicitCancellation
        ? { pendingCartReplacement: { proof: cartReplacement.proof } } : {}),
      ...(orderCancellation && !cancelOrderId && !selectedDishes && !cartControl && !cartReplacementAction
        ? { pendingOrderCancellation: { proof: orderCancellation.proof } } : {}),
      ...(cancelOrderId ? { cancelOrderId } : {}),
      ...(orderCancellationAction ? { orderCancellationAction } : {}),
      ...(cartReplacementAction ? { cartReplacementAction } : {}),
      ...(cartControl ? { cartControl } : {}),
      ...(selectedDishes ? { selectedDishes } : {}),
    };
    setReplying(true);
    setCartActionError(null);
    setConfirmation(null);
    setProfileConfirmation(null);
    setCartReplacement(null);
    setOrderCancellation(null);
    if (!cartControl && !silentAction) setDraft('');
    let receivedStateEvent = false;
    let turn = {
      id: ++turnId.current, message: silentAction ? '' : message, text: '', tools: [], dishes: [], order: null,
      error: '', replyStatus: '', responseLanguage,
    };
    const firstTurn = turn;
    setTurns((previous) => [...previous, firstTurn]);

    function updateTurn(changes) {
      const next = { ...turn, ...changes };
      turn = next;
      setTurns((previous) => previous.map((item) => item.id === next.id ? next : item));
    }

    try {
      await streamChat(currentToken, body, controller.signal, (event) => {
        if (controller.signal.aborted || activeReply.current !== controller) return;
        switch (event.type) {
          case 'reply_status':
            if (event.status === 'thinking' || event.status === 'writing') {
              updateTurn({ replyStatus: event.status });
            }
            break;
          case 'text':
            if (typeof event.text === 'string') updateTurn({ text: turn.text + event.text, replyStatus: '' });
            break;
          case 'catalogue':
            updateTurn({ dishes: catalogueDishes(event.dishes) });
            break;
          case 'tool_call':
            updateTurn({ replyStatus: '', tools: [...turn.tools, {
              id: turn.tools.length,
              name: event.name,
              status: 'Running',
            }] });
            break;
          case 'tool_result': {
            const call = turn.tools.find((tool) => tool.name === event.name && tool.status === 'Running');
            if (call) updateTurn({ tools: turn.tools.map((tool) => (
              tool.id === call.id ? { ...tool, status: event.ok ? 'Done' : 'Needs attention' } : tool
            )) });
            break;
          }
          case 'cart':
            receivedStateEvent = true;
            cartVersion.current += 1;
            setCart(event.cart);
            setCartStatus('');
            break;
          case 'order':
            if (event.order?.orderId) {
              updateTurn({ order: event.order });
              setTurns((previous) => previous.map((entry) => (
                entry.id !== turn.id && entry.order?.orderId === event.order.orderId
                  ? { ...entry, order: event.order } : entry
              )));
            }
            break;
          case 'confirmation':
            setConfirmation(event.confirmation?.id ? event.confirmation : null);
            if (event.confirmation?.id) {
              setProfileConfirmation(null);
              setCartReplacement(null);
              setOrderCancellation(null);
            }
            break;
          case 'profile_confirmation':
            setProfileConfirmation(event.confirmation?.id ? event.confirmation : null);
            if (event.confirmation?.id) {
              receivedStateEvent = true;
              setConfirmation(null);
              setCartReplacement(null);
              setOrderCancellation(null);
            }
            break;
          case 'cart_replacement':
            receivedStateEvent = true;
            setCartReplacement(event.confirmation?.proof ? event.confirmation : null);
            if (event.confirmation?.proof) {
              setConfirmation(null);
              setProfileConfirmation(null);
              setOrderCancellation(null);
            }
            break;
          case 'order_cancellation':
            receivedStateEvent = true;
            setOrderCancellation(event.confirmation?.proof ? event.confirmation : null);
            if (event.confirmation?.proof) {
              setConfirmation(null);
              setProfileConfirmation(null);
              setCartReplacement(null);
            }
            break;
          case 'profile_updated':
            receivedStateEvent = true;
            profileSaved();
            break;
          case 'error':
            throw new Error(event.message || 'Genie could not finish that request.');
        }
      });

      if (activeReply.current !== controller) return;
      if (!turn.text && !turn.tools.length && !turn.dishes.length && !turn.order && !receivedStateEvent) {
        throw new Error('Genie returned an empty reply.');
      }
      const shownDishes = turn.dishes.map(({ dishId, name, restaurantName }) => ({ dishId, name, restaurantName }));
      const answer = { role: 'assistant', content: turn.text.slice(0, 6000) || 'I showed the selected dishes.' };
      if (shownDishes.length) answer.shownDishes = shownDishes;
      history.current = [...history.current, ...(silentAction ? [] : [{ role: 'user', content: message }]),
        ...(turn.text || shownDishes.length ? [answer] : []),
      ].slice(-12);
    } catch (error) {
      if (activeReply.current !== controller) return;
      if (error.status === 401) {
        sessionExpired();
        if (!silentAction) setDraft(message);
        return;
      }
      setConfirmation(null);
      setProfileConfirmation(null);
      setCartReplacement(null);
      setOrderCancellation(null);
      updateTurn({ error: error.message });
      if (cartControl || silentAction) setCartActionError({ message: error.message, action: cartControl?.action });
      void refreshCart();
    } finally {
      if (activeReply.current === controller) {
        if (turn.tools.some((tool) => tool.status === 'Running')) {
          updateTurn({ tools: turn.tools.map((tool) => (
            tool.status === 'Running' ? { ...tool, status: 'Interrupted' } : tool
          )) });
        }
        activeReply.current = null;
        setReplying(false);
      }
    }
  }

  function controlCart(control) {
    if (control.action === 'set_eta_limit') {
      const limit = control.maxEtaMinutes;
      const message = limit == null ? 'Clear my cart delivery time limit' : `Set my cart delivery time limit to ${limit} minutes`;
      void send(message, { cartControl: control });
      return;
    }
    const item = cart?.items?.find(({ dishId }) => dishId === control.dishId);
    const name = item?.name || control.dishId;
    const messages = {
      set_quantity: `Set ${name} quantity to ${control.quantity}`,
      remove: `Remove ${name} from my cart`,
      clear: 'Clear my cart',
      preview: 'Preview my order',
    };
    void send(messages[control.action], { cartControl: control });
  }

  function decideCartReplacement(action) {
    if (cartReplacement) void send('Respond to cart replacement', { cartReplacementAction: action });
  }

  function requestOrderCancellation(orderId) {
    void send('Cancel this order', { cancelOrderId: orderId });
  }

  function decideOrderCancellation(action) {
    if (orderCancellation) void send('Respond to order cancellation', { orderCancellationAction: action });
  }

  return (
    <>
      <header className="site-header">
        <div className="site-bar">
          <a className="brand" href={HOME_PATH} onClick={(event) => navigate(event, HOME_PATH)} aria-label="Twiggy Genie home">
            <span className="brand-mark"><Icon name="sparkles" size={23} /></span>
            <span>Twiggy <span className="brand-secondary">Genie</span></span>
          </a>
          <nav className="account-bar" aria-label="Genie navigation">
            {!onChatPage && (
              <a className="button button-outline" href={HOME_PATH} onClick={(event) => navigate(event, HOME_PATH)}>
                <Icon name="chat" size={16} />Home
              </a>
            )}
            {!onConnectPage && (
              <a className="button button-outline connect-link" href={CONNECT_PATH}
                onClick={(event) => navigate(event, CONNECT_PATH)}><Icon name="plug" size={16} />Connect to MCP</a>
            )}
            <a className="button button-outline" href={EXPLORE_PATH} aria-current={onExplorePage ? 'page' : undefined}
              onClick={(event) => navigate(event, EXPLORE_PATH)}><Icon name="compass" size={16} />Explore</a>
            <a className="button button-outline" href={ORDERS_PATH} aria-current={onOrdersPage ? 'page' : undefined}
              onClick={(event) => navigate(event, ORDERS_PATH)}><Icon name="receipt" size={16} />Orders</a>
            <a className="button button-outline" href={GROUP_PATH} aria-current={onGroupPage ? 'page' : undefined}
              onClick={(event) => navigate(event, GROUP_PATH)}><Icon name="people" size={16} />Group order</a>
            {token && !onConnectPage && (
              <button className="button button-outline" type="button" disabled={replying} onClick={() => setShowPreferences(true)}>
                <Icon name="settings" size={16} />Preferences
              </button>
            )}
            <button className="button button-outline" type="button" onClick={token ? signOut : () => setAccount({})}>
              <Icon name={token ? 'logOut' : 'logIn'} size={16} />{token ? 'Sign out' : 'Sign in'}
            </button>
            {!token && (
              <button className="button button-primary" type="button" onClick={() => setAccount({ creating: true })}>
                Create account
              </button>
            )}
          </nav>
        </div>
      </header>
      {onConnectPage ? (
        <main className="workspace connect-page">
          <section className="connect-panel" aria-labelledby="connect-title">
            <nav className="connect-navigation" aria-label="Connect navigation">
              <a className="button button-link" href={HOME_PATH} onClick={backToChat}><Icon name="arrowLeft" size={16} />Back to chat</a>
            </nav>
            <h1 id="connect-title">Connect to MCP</h1>
            <p>Use a personal MCP token to connect Codex, Claude Desktop, or MCP Inspector to your Twiggy account.</p>
            {token ? <AssistantConnection token={token} onUnauthorized={sessionExpired} /> : (
              <button className="button button-primary" type="button" onClick={() => setAccount({})}>
                Sign in to generate a token
              </button>
            )}
          </section>
        </main>
      ) : onGroupPage ? (
        <GroupOrder token={token} onSignIn={() => setAccount({})} onUnauthorized={sessionExpired}
          renderComposer={(props) => <GroupChatComposer {...props} />} />
      ) : onExplorePage ? (
        <Explore token={token} onUnauthorized={sessionExpired} onSignIn={() => setAccount({})}
          onSelectDish={selectExploreDish} />
      ) : onOrdersPage ? (
        <Orders token={token} onUnauthorized={sessionExpired} onSignIn={() => setAccount({})}
          onChat={() => openPage(HOME_PATH)} />
      ) : (
        <main className="workspace chat-workspace">
          <Chat turns={turns} draft={draft} onDraft={setDraft} onAddSelection={addSelection} onSend={send} input={input}
            replying={replying} confirmation={confirmation} onNewChat={token ? newChat : null}
            profileConfirmation={profileConfirmation} cartReplacement={cartReplacement}
            onCartReplacementDecision={decideCartReplacement} orderCancellation={orderCancellation}
            onRequestOrderCancellation={requestOrderCancellation} onOrderCancellationDecision={decideOrderCancellation}
            token={token} welcomeVersion={welcomeVersion} onUnauthorized={sessionExpired}
            voice={voice} onMicrophone={toggleMicrophone} responseLanguage={responseLanguage}
            onResponseLanguage={setResponseLanguage} cart={cart} />
          <Cart value={cart} status={token ? cartStatus : 'Sign in to see your cart.'} actionError={cartActionError?.message}
            onAction={controlCart} busy={replying || Boolean(profileConfirmation)} hasPreview={Boolean(confirmation)} />
        </main>
      )}
      {account !== null && <AccountDialog message={account.message} initialCreating={account.creating}
        onClose={() => setAccount(null)} onLogin={signedIn} />}
      {token && showPreferences && (
        <PreferencesDialog token={token} onClose={() => setShowPreferences(false)} onUnauthorized={sessionExpired}
          onProfileSaved={profileSaved} cart={cart} cartStatus={cartStatus} cartBusy={replying || Boolean(profileConfirmation)}
          etaError={cartActionError?.action === 'set_eta_limit' ? cartActionError.message : null}
          onCartEtaChange={(maxEtaMinutes) => controlCart({ action: 'set_eta_limit', maxEtaMinutes })}
          onForgotten={(id) => {
            if (conversationId.current === id) resetConversation();
            else if (turns.length === 0) setWelcomeVersion((version) => version + 1);
          }} />
      )}
    </>
  );
}
