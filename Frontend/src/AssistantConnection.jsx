import { useEffect, useRef, useState } from 'react';
import { generateMcpToken, loadMcpToken, revokeMcpToken } from './api.js';

const DAY_MS = 24 * 60 * 60 * 1000;
const MAX_TOKEN_DAYS = 90;
const DEFAULT_DURATION = '30';
const dateTimeFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });

function localDateTime(timestamp) {
  const offset = new Date(timestamp).getTimezoneOffset() * 60_000;
  return new Date(timestamp - offset).toISOString().slice(0, 16);
}

function expiryRequest(duration, customExpiry) {
  if (duration !== 'custom') return { durationDays: Number(duration) };

  const now = Date.now();
  const expiry = new Date(customExpiry);
  const timestamp = expiry.getTime();
  if (!Number.isFinite(timestamp) || timestamp <= now || timestamp > now + MAX_TOKEN_DAYS * DAY_MS) {
    throw new Error(`Choose a future expiry within ${MAX_TOKEN_DAYS} days.`);
  }
  return { expiresAt: expiry.toISOString() };
}

export function AssistantConnection({ token, onUnauthorized }) {
  const [credential, setCredential] = useState(null);
  const [duration, setDuration] = useState(DEFAULT_DURATION);
  const [customExpiry, setCustomExpiry] = useState('');
  const [confirmation, setConfirmation] = useState(null);
  const [working, setWorking] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState(null);
  const [loadAttempt, setLoadAttempt] = useState(0);
  const backButton = useRef(null);
  const urlField = useRef(null);
  const tokenField = useRef(null);
  const pending = useRef(null);

  const mcpOrigin = import.meta.env.DEV ? 'http://127.0.0.1:8000' : window.location.origin;
  const mcpUrl = new URL('/mcp', mcpOrigin).href;
  const now = Date.now();
  const expiresAt = credential?.expiresAt;
  const expiryTimestamp = Date.parse(expiresAt);
  const active = expiryTimestamp > now;

  useEffect(() => () => pending.current?.abort(), []);

  useEffect(() => {
    const request = new AbortController();
    async function refresh() {
      try {
        const result = await loadMcpToken(token, request.signal);
        if (request.signal.aborted) return;
        if (result?.expiresAt !== null && !Number.isFinite(Date.parse(result?.expiresAt))) {
          throw new Error('Twiggy returned an unexpected MCP token status.');
        }
        setCredential({ expiresAt: result.expiresAt });
      } catch (failed) {
        if (request.signal.aborted) return;
        if (failed.status === 401) onUnauthorized();
        else setError(failed.message);
      }
    }
    void refresh();
    return () => request.abort();
  }, [token, onUnauthorized, loadAttempt]);

  useEffect(() => {
    if (confirmation) backButton.current?.focus();
  }, [confirmation]);

  useEffect(() => {
    if (!active) return undefined;
    let timer;
    function clearWhenExpired() {
      const remaining = expiryTimestamp - Date.now();
      if (remaining > 0) {
        timer = setTimeout(clearWhenExpired, Math.min(remaining, DAY_MS));
      } else {
        setCredential((current) => current?.expiresAt === expiresAt ? { expiresAt } : current);
        setNotice({ area: 'token', message: 'Your MCP token expired.' });
      }
    }
    clearWhenExpired();
    return () => clearTimeout(timer);
  }, [active, expiresAt, expiryTimestamp]);

  async function updateCredential(action, body) {
    if (pending.current) return;
    const request = new AbortController();
    pending.current = request;
    setWorking(true);
    setError('');
    setNotice(null);
    try {
      if (action === 'revoke') {
        await revokeMcpToken(token, request.signal);
        if (request.signal.aborted) return;
        setCredential({ expiresAt: null });
        setNotice({ area: 'token', message: 'MCP token revoked.' });
      } else {
        const result = await generateMcpToken(token, body, request.signal);
        if (request.signal.aborted) return;
        if (typeof result.token !== 'string' || !result.token || !Number.isFinite(Date.parse(result.expiresAt))) {
          throw new Error('Twiggy returned an unexpected MCP token response.');
        }
        setCredential({ expiresAt: result.expiresAt, token: result.token });
        setNotice({ area: 'token', message: 'MCP token generated.' });
      }
      setConfirmation(null);
    } catch (failed) {
      if (request.signal.aborted) return;
      if (failed.status === 401) onUnauthorized();
      else setError(failed.message);
    } finally {
      pending.current = null;
      if (!request.signal.aborted) setWorking(false);
    }
  }

  function requestGeneration(event) {
    event.preventDefault();
    setError('');
    try {
      const body = expiryRequest(duration, customExpiry);
      if (active) setConfirmation({ action: 'replace', body });
      else void updateCredential('generate', body);
    } catch (invalid) {
      setError(invalid.message);
    }
  }

  async function copy(value, label, field) {
    const area = field === urlField ? 'endpoint' : 'token';
    try {
      await navigator.clipboard.writeText(value);
      setNotice({ area, message: `${label} copied.` });
    } catch {
      field.current?.focus();
      field.current?.select();
      setNotice({ area, message: `Copy the ${label} manually from the field.` });
    }
  }

  const replacing = confirmation?.action === 'replace';
  const endpointNotice = notice?.area === 'endpoint' ? notice.message : '';
  const tokenNotice = notice?.area === 'token' ? notice.message : '';
  return (
    <div className="assistant-content">
      <section className="connect-card" aria-labelledby="mcp-endpoint-heading">
        <h2 id="mcp-endpoint-heading">Server endpoint</h2>
        <div className="account-form connect-copy-field">
          <label>MCP server URL <input ref={urlField} value={mcpUrl} readOnly spellCheck={false} /></label>
          <button className="button button-outline" type="button" onClick={() => void copy(mcpUrl, 'MCP server URL', urlField)}>
            Copy URL
          </button>
        </div>
        <p className={endpointNotice ? 'connect-help' : 'sr-only'} role="status">{endpointNotice}</p>
      </section>

      <section className="connect-card" aria-labelledby="mcp-token-heading" aria-busy={working}>
        <div className="connect-card-heading">
          <h2 id="mcp-token-heading">Personal token</h2>
          {credential && (
            <span className={`connect-token-state${active ? ' connect-token-active' : ''}`}>
              {active ? 'Active' : 'No active token'}
            </span>
          )}
        </div>
        {credential === null ? (
          error ? <button className="button button-outline assistant-retry" type="button" onClick={() => {
            setError('');
            setLoadAttempt((attempt) => attempt + 1);
          }}>Retry token status</button> : <p className="cart-message" role="status">Loading token status…</p>
        ) : (
          <>
            {active && <p className="connect-help">Expires <time dateTime={expiresAt}>{dateTimeFormat.format(expiryTimestamp)}</time>.</p>}
            {active && credential.token && (
              <div className="assistant-token">
                <div className="account-form connect-copy-field">
                  <label>Personal MCP token
                    <input ref={tokenField} value={credential.token} readOnly spellCheck={false} autoComplete="off"
                      aria-describedby="mcp-token-copy-help" />
                  </label>
                  <button className="button button-outline" type="button"
                    onClick={() => void copy(credential.token, 'MCP token', tokenField)}>Copy token</button>
                </div>
                <p id="mcp-token-copy-help">Copy this token before you leave the page. Twiggy shows it once.</p>
              </div>
            )}

            {confirmation ? (
              <div className="assistant-confirmation" role="group" aria-labelledby="confirm-token-change">
                <p id="confirm-token-change">
                  {replacing ? 'Replace your current token? Assistants using it will disconnect.'
                    : 'Revoke your current token? It will stop working in every connected assistant.'}
                </p>
                <div className="account-actions">
                  <button className="button button-outline" type="button" ref={backButton} disabled={working}
                    onClick={() => { setConfirmation(null); setError(''); }}>Keep current token</button>
                  <button className="button button-primary" type="button" disabled={working}
                    onClick={() => void updateCredential(confirmation.action, confirmation.body)}>
                    {replacing ? 'Confirm replacement' : 'Confirm revocation'}
                  </button>
                </div>
              </div>
            ) : (
              <form className="account-form" onSubmit={requestGeneration}>
                <div className="connect-expiry-fields">
                  <label>Token expiry
                    <select value={duration} onChange={(event) => setDuration(event.target.value)} disabled={working}>
                      <option value="1">1 day</option>
                      <option value="7">7 days</option>
                      <option value="30">30 days</option>
                      <option value="90">90 days</option>
                      <option value="custom">Custom date and time</option>
                    </select>
                  </label>
                  {duration === 'custom' && (
                    <label>Expiry date and time (local)
                      <input type="datetime-local" value={customExpiry}
                        min={localDateTime((Math.floor(now / 60_000) + 1) * 60_000)} required
                        max={localDateTime(now + MAX_TOKEN_DAYS * DAY_MS)} disabled={working}
                        aria-describedby="mcp-expiry-help" onChange={(event) => setCustomExpiry(event.target.value)} />
                      <span className="connect-help" id="mcp-expiry-help">Choose a future time within 90 days.</span>
                    </label>
                  )}
                </div>
                <div className="account-actions">
                  <button className="button button-primary" type="submit" disabled={working}>
                    {active ? 'Replace token' : 'Generate MCP token'}
                  </button>
                  {active && (
                    <button className="button button-outline" type="button" disabled={working} onClick={() => {
                      setError('');
                      setConfirmation({ action: 'revoke' });
                    }}>Revoke token</button>
                  )}
                </div>
              </form>
            )}
          </>
        )}

        {error && <p className="form-error" role="alert">{error}</p>}
        <p className={working || tokenNotice ? 'connect-help' : 'sr-only'} role="status">
          {working ? 'Updating your token…' : tokenNotice}
        </p>
      </section>

      <section className="connect-card assistant-client-setup" aria-labelledby="mcp-client-heading">
        <h2 id="mcp-client-heading">Set up your client</h2>
        <details>
          <summary>Codex</summary>
          <p>Add this section to your <code>~/.codex/config.toml</code>.</p>
          <pre>{`[mcp_servers.twiggy]\nurl = ${JSON.stringify(mcpUrl)}\nbearer_token_env_var = "TWIGGY_MCP_TOKEN"`}</pre>
          <p>Set <code>TWIGGY_MCP_TOKEN</code> to your personal token in the environment that launches Codex, then restart Codex.</p>
        </details>
        <details>
          <summary>Claude Desktop</summary>
          <ol>
            <li>Add a custom web connector in <strong>Customize → Connectors</strong>.</li>
            <li>Enter the public HTTPS MCP server URL.</li>
            <li>Choose <strong>API key</strong> and <strong>Authorization: Bearer</strong>, then paste the token.</li>
          </ol>
          <p>If you see <strong>Request headers</strong>, set <code>Authorization</code> to <code>Bearer &lt;token&gt;</code>.</p>
        </details>
        <details>
          <summary>MCP Inspector</summary>
          <ol>
            <li>Choose <strong>Streamable HTTP</strong> and paste the server URL above.</li>
            <li>Send the personal token as <code>Authorization: Bearer &lt;token&gt;</code>.</li>
            <li>Select <strong>Connect</strong>, then <strong>List Tools</strong>.</li>
          </ol>
        </details>
      </section>
    </div>
  );
}
