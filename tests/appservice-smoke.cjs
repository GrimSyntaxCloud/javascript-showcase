'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const {spawn} = require('node:child_process');
const {join, resolve} = require('node:path');
const {MongoMemoryServer} = require('../apps/field/api/node_modules/mongodb-memory-server');
const {MongoClient} = require('../apps/field/api/node_modules/mongodb');
const {cacheIdentity} = require('../apps/field/api/lib/cache');
const processes = [];

async function start(app, db = {}) {
  const cwd = resolve(__dirname, '..', 'release', 'appservice-' + app);
  const child = spawn(process.execPath, ['server.cjs'], {
    cwd,
    env:{PATH:process.env.PATH, HOST:'127.0.0.1', PORT:'0', ...db},
    stdio:['ignore', 'pipe', 'pipe'],
  });
  processes.push(child);
  const port = await new Promise((resolve, reject) => {
    let output = '';
    const timer = setTimeout(() => reject(new Error('Server startup timed out.')), 10000);
    child.stdout.setEncoding('utf8');
    child.stdout.on('data', chunk => {
      output += chunk;
      const match = output.match(/listening on port (\d+)/);
      if (match) {clearTimeout(timer); resolve(match[1]);}
    });
    child.once('error', error => {clearTimeout(timer); reject(error);});
    child.once('exit', code => {clearTimeout(timer); reject(new Error('Server exited: '+ code));});
  });
  return 'http://127.0.0.1:' + port;
}
async function expect(url, status) {
  const r = await fetch(url);
  assert.equal(r.status, status, url);
  assert.equal(r.headers.get('x-content-type-options'), 'nosniff');
  assert.match(r.headers.get('content-security-policy'), /frame-ancestors 'none'/);
  assert.equal(r.headers.get('x-frame-options'), 'DENY');
  return r;
}

test.after(() => {for (const child of processes) child.kill();});
test('Interval package: real HTTP registration and static chart assets', async () => {
  const base = await start('interval');
  assert.match(await (await expect(base+'/', 200)).text(), /INTERVAL/i);
  for (const path of ['/app.js','/style.css','/fonts/Anton-Regular.ttf','/fonts/OFL.txt']) await expect(base+path,200);
  assert.deepEqual(await (await expect(base+'/api/health',200)).json(), {status:'ok',service:'interval',persistentRegistrations:false});
  const statistics = await (await expect(base+'/api/statistics',200)).json();
  const form={username:'Alex Demo',email:'alex@example.com',phone:'202-555-0142',age:'22',profession:'college',experience:'2',comment:'Learning'};
  const submit = async body => fetch(base+'/api/registration',{method:'POST',headers:{'Content-Type':'application/json'},body});
  const result = await submit(JSON.stringify(form));
  assert.equal(result.status,200);
  assert.match((await result.json()).message,/discarded/);
  assert.equal(result.headers.get('cache-control'),'no-store');
  assert.equal((await submit('{}')).status,400);
  assert.equal((await submit('{')).status,400);
  assert.equal((await submit('a'.repeat(17000))).status,413);
  const oversizedStream = new ReadableStream({
    start(controller) {controller.enqueue(new TextEncoder().encode('a'.repeat(17000))); controller.close();}
  });
  assert.equal((await fetch(base+'/api/registration',{method:'POST',headers:{'Content-Type':'application/json'},body:oversizedStream,duplex:'half'})).status,413);
  assert.deepEqual(await (await expect(base+'/api/statistics',200)).json(),statistics);
  await expect(base+'/api/registration',405);
  await expect(base+'/staticwebapp.config.json',404);
  await expect(base+'/package-lock.json',404);
  await expect(base+'/api/handlers.js',404);
});
test('FIELD package: same-origin real handler uses a local synthetic shared cache', async t => {
  const mongo = await MongoMemoryServer.create();
  t.after(async()=>{await client?.close(); await mongo.stop();});
  const client = new MongoClient(mongo.getUri());
  await client.connect();
  const col = client.db('field_candidate_smoke').collection('field_cache');
  const sampleTime = new Date();
  const fixture = {properties:{meta:{updated_at:sampleTime.toISOString()},timeseries:[{time:sampleTime.toISOString(),data:{instant:{details:{air_temperature:12}}}}]}};
  const identity = cacheIdentity('41.59,-93.63');
  await col.insertOne({_id:identity.id,keyHash:identity.keyHash,
    body:fixture,providerExpiresAt:new Date(Date.now()+60000),expiresAt:new Date(Date.now()+60000)});
  const base = await start('field',{MONGODB_URI:mongo.getUri(),MONGODB_DATABASE:'field_candidate_smoke',MONGODB_COLLECTION:'field_cache'});
  const homepage = await expect(base+'/',200);
  assert.match(homepage.headers.get('permissions-policy'),/geolocation=\(self\)/);
  assert.match(await homepage.text(), /FIELD/i);
  for (const path of ['/app.js','/style.css','/core.mjs','/cities.json']) await expect(base+path,200);
  assert.deepEqual(await (await expect(base+'/api/health',200)).json(), {status:'ok',service:'field-weather',cache:'shared'});
  assert.deepEqual(await (await expect(base+'/api/weather?lat=41.586&lon=-93.625',200)).json(),fixture);
  assert.equal(await col.countDocuments({}),1); // cache hit; no new gate or upstream request
  await expect(base+'/api/weather?lat=100&lon=1',400);
  await expect(base+'/api/lib/database.js',404);
  await expect(base+'/server.cjs',404);
  const head = await fetch(base+'/cities.json',{method:'HEAD'});
  assert.equal(head.status,200);
  assert.ok(Number(head.headers.get('content-length')) > 10000);
});
test('FIELD explicitly fails unavailable without any database configuration', async () => {
  const base = await start('field');
  const r = await expect(base+'/api/health',503);
  assert.deepEqual(await r.json(),{status:'unavailable',service:'field-weather'});
});
