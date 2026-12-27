const GROUPS = '/genie/group-orders';
const RESTAURANTS = '/genie/group-catalogue/restaurants';
const chatPath = (groupId) => `${GROUPS}/${encodeURIComponent(groupId)}/chat`;

async function request(path, token, signal, method = 'GET', body) {
  const headers = { Accept: 'application/json', Authorization: `Bearer ${token}` };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await fetch(path, { method, headers, signal, body: JSON.stringify(body) });
  if (response.status === 204) return null;

  const data = await response.json().catch(() => null);
  if (response.ok && data !== null) return data;

  let message = `The group order request failed (${response.status}).`;
  if (typeof data?.message === 'string') message = data.message;
  else if (typeof data?.detail === 'string') message = data.detail;
  else if (typeof data?.detail?.[0]?.msg === 'string') message = data.detail[0].msg;
  throw Object.assign(new Error(message), { status: response.status, data });
}

export const groupApi = {
  restaurants: (token, signal) => request(RESTAURANTS, token, signal),
  menu: (token, restaurantId, signal) => request(`${RESTAURANTS}/${encodeURIComponent(restaurantId)}/menu`, token, signal),
  create: (token, body, signal) => request(GROUPS, token, signal, 'POST', body),
  join: (token, inviteToken, signal) => request(`${GROUPS}/join`, token, signal, 'POST', { inviteToken }),
  view: (token, groupId, signal) => request(`${GROUPS}/${groupId}`, token, signal),
  chatHistory: (token, groupId, signal) => request(chatPath(groupId), token, signal),
  chatMembers: (token, groupId, signal) => request(`${chatPath(groupId)}/members`, token, signal),
  sendChat: (token, groupId, text, signal) => request(chatPath(groupId), token, signal, 'POST', { text }),
  chatSocket: (groupId) => {
    const url = new URL(`${chatPath(groupId)}/ws`, window.location.origin);
    url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
    return new WebSocket(url);
  },
  setItem: (token, groupId, dishId, quantity, signal) =>
    request(`${GROUPS}/${groupId}/items/${encodeURIComponent(dishId)}`, token, signal, 'PUT', { quantity }),
  removeItem: (token, groupId, dishId, signal) =>
    request(`${GROUPS}/${groupId}/items/${encodeURIComponent(dishId)}`, token, signal, 'DELETE'),
  revokeInvite: (token, groupId, signal) => request(`${GROUPS}/${groupId}/invite`, token, signal, 'DELETE'),
  preview: (token, groupId, signal) => request(`${GROUPS}/${groupId}/preview`, token, signal, 'POST'),
  checkout: (token, confirmationId, signal) =>
    request(`${GROUPS}/checkout`, token, signal, 'POST', { confirmationId }),
};
