'use strict';
const assert=require('node:assert/strict');
const fs=require('node:fs');
const {spawn}=require('node:child_process');
const {once}=require('node:events');
const crypto=require('node:crypto');
const path=require('node:path');
const dependencyRoot=process.env.FIELD_TEST_NODE_MODULES;
if(!dependencyRoot)throw new Error('Set FIELD_TEST_NODE_MODULES to the isolated directory containing mongodb-memory-server and mongodb.');
const {MongoMemoryServer}=require(path.join(dependencyRoot,'mongodb-memory-server'));
const {MongoClient}=require(path.join(dependencyRoot,'mongodb'));
const JAVA=process.env.TEST_JAVA||'java';
const cwd=path.resolve(__dirname,'..');
const cleanEnv={PATH:process.env.PATH,HOST:'127.0.0.1',PORT:'0'};
const processes=[];
const fixture={properties:{meta:{updated_at:new Date().toISOString()},timeseries:[{time:new Date().toISOString(),data:{instant:{details:{air_temperature:12}}}}]}};
const $=s=>crypto.createHash('sha256').update(s).digest('hex');
function runJava(args,env){
 const p=spawn(JAVA,args,{cwd,env:{...cleanEnv,...env},stdio:'inherit'});
 return once(p,'exit').then(([code])=>assert.equal(code,0));
}
async function launch(db={}){
 const proc=spawn(JAVA,['-Xms32m','-Xmx128m','-XX:ActiveProcessorCount=2','-jar','app.jar'],{cwd:path.join(cwd,'package'),env:{...cleanEnv,...db},stdio:['ignore','pipe','pipe']});
 processes.push(proc);
 const port=await new Promise((resolve,reject)=>{
   const timer=setTimeout(()=>reject(new Error('Java startup timed out')),15000);
   let output='';
   proc.stdout.setEncoding('utf8').on('data',chunk=>{
    output+=chunk;
    const m=output.match(/listening on port (\d+)/);
    if(m){clearTimeout(timer);resolve(m[1]);}
   });
   proc.once('error',err=>{clearTimeout(timer);reject(err)});
   proc.once('exit',code=>{clearTimeout(timer);reject(new Error('Java app exited '+code))});
 });
 return 'http://127.0.0.1:'+port;
}
async function expect(base,p,status,options={}){
 const res=await fetch(base+p,options);
 assert.equal(res.status,status,p);
 assert.equal(res.headers.get('x-content-type-options'),'nosniff');
 assert.equal(res.headers.get('x-frame-options'),'DENY');
 assert.equal(res.headers.get('referrer-policy'),'no-referrer');
 assert.match(res.headers.get('content-security-policy'),/frame-ancestors 'none'/);
 assert.match(res.headers.get('permissions-policy'),/geolocation=\(self\)/);
 return res;
}
async function main(){
 const server=await MongoMemoryServer.create();
 const client=new MongoClient(server.getUri());
 try{
  await client.connect();
  const serverInfo=await client.db('admin').command({buildInfo:1});
  console.log('Test MongoDB server version:',serverInfo.version);
  await runJava(['-cp','classes:test-classes:lib/*','WeatherCacheTest'],{TEST_MONGO_URI:server.getUri()});
  const col=client.db('field_java_smoke').collection('cache');
  const hash=$('41.59,-93.63');
  await col.insertOne({_id:'slot-'+(parseInt(hash.slice(0,8),16)%64),keyHash:hash,body:fixture,
    expiresAt:new Date(Date.now()+60000),providerExpiresAt:new Date(Date.now()+60000)});
  const base=await launch({MONGODB_URI:server.getUri(),MONGODB_DATABASE:'field_java_smoke',MONGODB_COLLECTION:'cache'});
  for(const file of ['index.html','style.css','app.js','core.mjs','cities.json']){
    const response=await expect(base,file==='index.html'?'/':'/'+file,200);
    assert.equal($(Buffer.from(await response.arrayBuffer())),$(fs.readFileSync(path.join(cwd,'static',file))));
  }
  assert.deepEqual(await (await expect(base,'/api/health',200)).json(),{status:'ok',service:'field-weather',cache:'shared'});
  assert.deepEqual(await (await expect(base,'/api/weather?lat=41.586&lon=-93.625',200)).json(),fixture);
  assert.equal(await col.countDocuments({}),1); // actual cache hit without provider call
  await expect(base,'/api/weather?lat=99&lon=1',400);
  await expect(base,'/api/weather?lat=inf&lon=1',400);
  await expect(base,'/api/weather?lat=0&lon=0',405,{method:'POST'});
  for(const hidden of ['/api/handlers.js','/src/FieldApp.java','/app.jar','/lib/bson-5.17.0.jar','/staticwebapp.config.json','/../app.jar','/%2e%2e/app.jar']){
    await expect(base,hidden,404);
  }
  const head=await expect(base,'/cities.json',200,{method:'HEAD'});
  assert.ok(Number(head.headers.get('content-length'))>10000);
  await col.insertOne({_id:'gate',nextAllowedAt:new Date(Date.now()+30000),blockedUntil:new Date(Date.now()+30000),expiresAt:new Date(Date.now()+60000)});
  const throttled=await expect(base,'/api/weather?lat=1&lon=1',429);
  assert.equal(throttled.headers.get('retry-after'),'60');
  const noDB=await launch();
  assert.deepEqual(await (await expect(noDB,'/api/health',503)).json(),{status:'unavailable',service:'field-weather'});
  await expect(noDB,'/api/weather?lat=0&lon=0',503);
  console.log('PASS Java package HTTP smoke: exact static assets, health, cache-hit forecast, invalid coordinates, shared gate, no DB fail-closed, private routes, headers.');
 } finally {
  for(const p of processes)p.kill();
  await client.close();
  await server.stop();
 }
}
main().catch(error=>{console.error(error.message);process.exitCode=1});
