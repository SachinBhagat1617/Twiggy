import assert from 'node:assert/strict';
import { test } from 'node:test';
import { streamChat } from '../src/api.js';

test('chat delivers partial text and writing status before the response ends', { timeout: 2000 }, async (context) => {
  let connection;
  const stream = new ReadableStream({ start(controller) { connection = controller; } });
  context.mock.method(globalThis, 'fetch', async () => new Response(stream, {
    headers: { 'Content-Type': 'text/event-stream' },
  }));

  const events = [];
  const first = { type: 'text', text: 'I found a lunch option for ₹250.' };
  const last = { type: 'text', text: ' Would you like to see its menu?' };
  const status = { type: 'reply_status', status: 'writing' };
  let firstTextArrived;
  const firstText = new Promise((resolve) => { firstTextArrived = resolve; });
  const finish = streamChat('test-token', { message: 'What can I order?' }, undefined, (event) => {
    events.push(event);
    if (event.type === 'text') firstTextArrived();
  });

  const encoder = new TextEncoder();
  connection.enqueue(encoder.encode(`data: ${JSON.stringify(status)}\r\n\r\n`));
  const frame = encoder.encode(`data: ${JSON.stringify(first)}\r\n\r\n`);
  const rupeeByte = frame.indexOf(0xe2);
  connection.enqueue(frame.slice(0, rupeeByte + 1));
  connection.enqueue(frame.slice(rupeeByte + 1));

  await firstText;
  assert.deepEqual(events, [status, first]);

  connection.enqueue(encoder.encode(`data: ${JSON.stringify(last)}\n\n`));
  connection.close();
  await finish;
  assert.deepEqual(events, [status, first, last]);
});
