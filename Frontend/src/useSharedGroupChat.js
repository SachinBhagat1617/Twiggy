import { useCallback, useEffect, useState } from 'react';
import { groupApi } from './groupApi.js';
import { mergeGroupMessages } from './groupChat.js';

const EMPTY = { groupId: null, messages: [], connection: 'connecting' };

export function useSharedGroupChat(token, groupId, onUnauthorized) {
  const [room, setRoom] = useState(EMPTY);

  const append = useCallback((incoming) => {
    if (!incoming.length) return;
    setRoom((current) => current.groupId !== groupId ? current : {
      ...current, messages: mergeGroupMessages(current.messages, incoming),
    });
  }, [groupId]);

  useEffect(() => {
    setRoom({ ...EMPTY, groupId });
    if (!groupId) return;
    const controller = new AbortController();
    const { signal } = controller;
    let socket;
    let retryTimer;
    let delay = 750;
    let cursor;

    function setConnection(connection) {
      setRoom((current) => current.groupId === groupId && current.connection !== connection
        ? { ...current, connection } : current);
    }

    function loadHistory() {
      groupApi.chatHistory(token, groupId, signal).then((messages) => {
        if (!signal.aborted) append(messages);
      }).catch((error) => {
        if (!signal.aborted && error.status === 401) onUnauthorized();
      });
    }

    function subscribe() {
      const connection = groupApi.chatSocket(groupId);
      socket = connection;
      connection.onopen = () => {
        if (!signal.aborted) connection.send(JSON.stringify({ token, after: cursor }));
      };
      connection.onmessage = (event) => {
        if (signal.aborted) return;
        let frame;
        try { frame = JSON.parse(event.data); } catch { return; }
        if (frame?.type !== 'messages' || !Array.isArray(frame.messages)) return;
        setConnection('live');
        delay = 750;
        for (const message of frame.messages) cursor = Math.max(cursor ?? 0, message.id);
        append(frame.messages);
      };
      connection.onclose = ({ code }) => {
        if (signal.aborted) return;
        if (code === 4401) {
          onUnauthorized();
          return;
        }
        if (code === 4403) {
          setConnection('unavailable');
          return;
        }
        if (code !== 1000) setConnection('refreshing');
        retryTimer = window.setTimeout(() => {
          loadHistory();
          subscribe();
        }, delay);
        delay = Math.min(delay * 2, 10_000);
      };
    }

    loadHistory();
    subscribe();
    return () => {
      controller.abort();
      window.clearTimeout(retryTimer);
      socket?.close();
    };
  }, [append, groupId, onUnauthorized, token]);

  async function sendMessage(text, signal) {
    const incoming = await groupApi.sendChat(token, groupId, text, signal);
    if (!signal.aborted) append(incoming);
  }

  return { ...(room.groupId === groupId ? room : EMPTY), sendMessage };
}
