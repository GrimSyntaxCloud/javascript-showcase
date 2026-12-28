'use strict';

// Single-origin HTTP adapter for the two existing projects. It deliberately
// reuses their handlers rather than duplicating registration/weather logic.
const {createServer} = require('node:http');
const {createReadStream, statSync} = require('node:fs');
const {join} = require('node:path');
const app = require('./appservice-app.json').app;
if (!['field', 'interval'].includes(app)) throw new Error('Unknown application.');
const handlers = require('./api/handlers.js');
const swaconfig = require('./site/staticwebapp.config.json');
const security = {
  ...swaconfig.globalHeaders,
  'Strict-Transport-Security': 'max-age=31536000',
  'Permissions-Policy': app === 'field' ? 'geolocation=(self), camera=(), microphone=()' : 'geolocation=(), camera=(), microphone=()',
};
const maxBody = 16 * 1024;
const api = new Map([
  ['/api/health', ['GET', handlers.health]],
  ...(app === 'field'
    ? [['/api/weather', ['GET', handlers.weather]]]
    : [['/api/statistics', ['GET', handlers.statistics]], ['/api/registration', ['POST', handlers.registration]]]),
]);
const files = new Map([
  ['/index.html', ['index.html', 'text/html; charset=utf-8']],
  ['/app.js', ['app.js', 'text/javascript; charset=utf-8']],
  ['/style.css', ['style.css', 'text/css; charset=utf-8']],
  ...(app === 'field'
    ? [['/core.mjs', ['core.mjs', 'text/javascript; charset=utf-8']], ['/cities.json', ['cities.json', 'application/json; charset=utf-8']]]
    : [['/fonts/Anton-Regular.ttf', ['fonts/Anton-Regular.ttf', 'font/ttf']], ['/fonts/OFL.txt', ['fonts/OFL.txt', 'text/plain; charset=utf-8']]]),
]);
for (const [path, [relative, type]] of files) {
  const file = join(__dirname, 'site', relative);
  const info = statSync(file);
  if (!info.isFile()) throw new Error('Static asset missing.');
  files.set(path, {file, type, size: info.size});
}
files.set('/', files.get('/index.html'));

function json(res, status, body, extraHeaders = {}) {
  res.writeHead(status, {...security, 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...extraHeaders});
  res.end(JSON.stringify(body));
}
function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', chunk => {
      size += chunk.length;
      if (size > maxBody) {
        req.pause();
        reject(Object.assign(new Error('Request too large.'), {status:413}));
      } else chunks.push(chunk);
    });
    req.once('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.once('error', reject);
    req.once('aborted', () => reject(new Error('Request aborted.')));
  });
}
const server = createServer({requestTimeout:30000, headersTimeout:15000, maxHeaderSize:8192}, async (req, res) => {
  try {
    // Origin-form requests only. Never use a caller-controlled Host to parse.
    if (!req.url?.startsWith('/') || req.url.startsWith('//')) {
      return json(res, 400, {error:'Invalid request.'}, {Connection:'close'});
    }
    const url = new URL(req.url, 'http://localhost');
    const route = api.get(url.pathname);
    if (route) {
      const [method, handler] = route;
      if (req.method !== method) {
        return json(res, 405, {error:'Method not allowed.'}, {Allow:method, Connection:'close'});
      }
      if (method === 'POST' && Number(req.headers['content-length']) > maxBody) {
        return json(res, 413, {error:'Request too large.'}, {Connection:'close'});
      }
      if (method === 'GET' && (Number(req.headers['content-length']) > 0 || req.headers['transfer-encoding'])) {
        return json(res, 400, {error:'Invalid request.'}, {Connection:'close'});
      }
      let body;
      // Bound the raw stream even when Content-Length is absent; the original
      // registration handler applies its own parsed content/validation limits.
      if (method === 'POST') body = await readBody(req);
      const answer = await handler({url:url.href, headers:new Headers(req.headers), text:async()=>body});
      return json(res, answer.status, answer.jsonBody, answer.headers);
    }
    if (req.method !== 'GET' && req.method !== 'HEAD') {
      return json(res, 405, {error:'Method not allowed.'}, {Allow:'GET, HEAD', Connection:'close'});
    }
    if (Number(req.headers['content-length']) > 0 || req.headers['transfer-encoding']) {
      return json(res, 400, {error:'Invalid request.'}, {Connection:'close'});
    }
    const asset = files.get(url.pathname);
    if (!asset) return json(res, 404, {error:'Not found.'});
    res.writeHead(200, {...security, 'Content-Type':asset.type, 'Content-Length':asset.size, 'Cache-Control':'no-cache'});
    if (req.method === 'HEAD') return res.end();
    const input = createReadStream(asset.file);
    res.once('close', () => input.destroy());
    input.once('error', () => res.destroy());
    input.pipe(res);
  } catch (error) {
    if (res.headersSent) return res.destroy();
    // Never log raw errors, URLs, headers, credentials or registration data.
    if (error?.status === 413) return json(res, 413, {error:'Request too large.'}, {Connection:'close'});
    return json(res, 500, {error:'The demo service could not complete your request.'}, {Connection:'close'});
  }
});
server.maxHeadersCount = 64;
const port = Number(process.env.PORT || 8080);
if (!Number.isInteger(port) || port < 0 || port > 65535) throw new Error('Invalid port.');
server.listen(port, process.env.HOST === '127.0.0.1' ? '127.0.0.1' : '0.0.0.0', () => {
  console.log(`App Service candidate listening on port ${server.address().port}`);
});
