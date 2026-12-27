async function requireSuccess(response) {
  if (response.ok) return response;

  let message = `Request failed (${response.status}).`;
  try {
    const body = await response.json();
    const detail = body.message ?? body.detail;
    if (typeof detail === 'string') message = detail;
    else if (typeof detail?.message === 'string') message = detail.message;
    else if (Array.isArray(detail) && detail[0]?.msg) message = detail[0].msg;
  } catch {
    // An upstream proxy may return an HTML page.
  }
  throw Object.assign(new Error(message.slice(0, 400)), { status: response.status });
}

async function request(path, { token, body, signal, stream = false, method, cache } = {}) {
  const headers = { Accept: stream ? 'text/event-stream' : 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const options = { headers, signal, method, cache };
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
    options.method = method ?? 'POST';
    options.body = JSON.stringify(body);
  }
  return requireSuccess(await fetch(path, options));
}

export async function signup(details) {
  await request('/genie/auth/signup', { body: details });
}

export async function loadSignupOptions(signal) {
  const response = await request('/genie/signup-options', { signal });
  return response.json();
}

export async function login(credentials) {
  const response = await request('/genie/auth/login', { body: credentials });
  const data = await response.json();
  if (typeof data.token !== 'string' || !data.token) {
    throw new Error('Twiggy did not return a sign-in token.');
  }
  return data.token;
}

export async function loadCart(token, signal) {
  const response = await request('/genie/cart', { token, signal });
  const data = await response.json();
  return data.cart ?? data;
}

export async function loadRecommendations(token, signal) {
  const response = await request('/genie/recommendations', { token, signal });
  return response.json();
}

export async function browseCatalogue(token, filters, signal) {
  const response = await request(`/genie/catalogue?${new URLSearchParams(filters)}`, { token, signal });
  return response.json();
}

export async function browseRestaurantMenu(token, restaurantId, filters, signal) {
  const response = await request(`/genie/catalogue/${encodeURIComponent(restaurantId)}/menu?${new URLSearchParams(filters)}`,
    { token, signal });
  return response.json();
}

export async function loadWeather(token, signal) {
  const response = await request('/genie/weather', { token, signal });
  return response.json();
}

export async function loadPreferences(token, signal) {
  const response = await request('/genie/memory', { token, signal, cache: 'no-store' });
  return response.json();
}

export async function loadProfile(token, signal) {
  const response = await request('/genie/profile', { token, signal, cache: 'no-store' });
  return response.json();
}

export async function updateProfile(token, body, signal) {
  const response = await request('/genie/profile', { token, body, signal, method: 'PATCH' });
  return response.json();
}

export async function forgetPreference(token, conversationId, signal) {
  await request(`/genie/memory/${encodeURIComponent(conversationId)}`, { token, signal, method: 'DELETE' });
}

export async function loadMcpToken(token, signal) {
  const response = await request('/genie/mcp-token', { token, signal });
  return response.json();
}

export async function generateMcpToken(token, body, signal) {
  const response = await request('/genie/mcp-token', { token, body, signal });
  return response.json();
}

export async function revokeMcpToken(token, signal) {
  await request('/genie/mcp-token', { token, signal, method: 'DELETE' });
}

export async function loadOrders(token, page, signal) {
  const response = await request(`/genie/orders?limit=20&page=${page}`, { token, signal });
  return response.json();
}

export async function cancelOwnedOrder(token, orderId, signal) {
  const response = await request(`/genie/orders/${encodeURIComponent(orderId)}/cancel`, { token, signal, method: 'POST' });
  return response.json();
}

export async function advanceDemoOrder(token, orderId, expectedStatus, signal) {
  const response = await request(`/genie/orders/${encodeURIComponent(orderId)}/demo/advance`, {
    token, body: { expectedStatus }, signal,
  });
  return response.json();
}

export async function trackOwnedOrder(token, orderId, signal, onEvent) {
  const response = await request(`/genie/orders/${encodeURIComponent(orderId)}/events`, { token, signal, stream: true });
  return readEvents(response, onEvent);
}

export async function streamChat(token, body, signal, onEvent) {
  const response = await request('/genie/chat', { token, body, signal, stream: true });
  return readEvents(response, onEvent);
}

async function readEvents(response, onEvent) {
  if (!response.body) throw new Error('The chat response could not be opened.');
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';

  function readFrame(frame) {
    const data = frame.split(/\r?\n/)
      .filter((line) => line.startsWith('data:'))
      .map((line) => line.slice(5).replace(/^ /, ''))
      .join('\n');
    if (data) onEvent(JSON.parse(data));
  }

  try {
    while (true) {
      const { done, value } = await reader.read();
      buffer += decoder.decode(value, { stream: !done });
      const frames = buffer.split(/\r?\n\r?\n/);
      buffer = frames.pop();
      for (const frame of frames) readFrame(frame);
      if (done) break;
    }
    if (buffer.trim()) readFrame(buffer);
  } finally {
    await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}
