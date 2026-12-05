import assert from 'node:assert/strict';
import { createServer } from 'node:http';

// Numai pentru browser-check.sh: fara relay, destinatari reali sau configuratie de productie.
const port = Number(process.env.REWARDHUB_MAIL_SINK_PORT);
assert.ok(Number.isInteger(port) && port > 0);
const messages = [], keys = new Set();
const server = createServer(async (req, res) => {
  res.setHeader('Content-Type', 'application/json');
  const url = new URL(req.url, 'http://127.0.0.1');
  if (req.method === 'GET' && url.pathname === '/health') return res.end('{"status":"UP"}');
  if (req.method === 'GET' && url.pathname === '/messages') {
    return res.end(JSON.stringify(messages.filter((message) => message.to.includes(url.searchParams.get('email')))));
  }
  if (req.method !== 'POST' || url.pathname !== '/emails') { res.statusCode = 404; return res.end('{}'); }
  try {
    assert.equal(req.headers.authorization, 'Bearer isolated-browser-mail');
    let body = '';
    for await (const chunk of req) { body += chunk; assert.ok(body.length < 65536); }
    const message = JSON.parse(body);
    assert.ok(message.to.length === 1 && message.to[0].endsWith('@rewardhub.test'));
    const key = req.headers['idempotency-key'];
    assert.match(key, /^rewardhub-identity\//);
    if (!keys.has(key)) { messages.push(message); keys.add(key); }
    res.end('{"id":"isolated-test-message"}');
  } catch { res.statusCode = 400; res.end('{"error":"Invalid synthetic message"}'); }
});
server.listen(port, '127.0.0.1', () => console.log('Isolated identity mail sink ready.'));
process.on('SIGTERM', () => server.close());
