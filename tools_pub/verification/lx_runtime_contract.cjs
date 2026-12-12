// Run with Node.js: node tools_pub/verification/lx_runtime_contract.cjs
// Executes the actual WebView runtime, with a deterministic native bridge.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const crypto = require('node:crypto');
const path = require('node:path');
const root = path.resolve(__dirname, '../..');
const source = fs.readFileSync(path.join(root, 'modules/platform/src/main/java/moe/ouom/neriplayer/platform/customsource/LxBootstrapHtml.kt'), 'utf8');
const runtime = source.match(/private val LX_RUNTIME_JS = """\r?\n([\s\S]*?)\r?\n"""\.trimIndent\(\)/)[1];
const requests = [];
const results = [];
const aborted = [];
const context = vm.createContext({
  btoa: s => Buffer.from(s, 'latin1').toString('base64'),
  atob: s => Buffer.from(s, 'base64').toString('latin1'),
  addEventListener() {},
  NeriBridge: {
    log() {}, onScriptError(message) { throw Error(message); },
    httpRequest(id, url, options) { requests.push({ id, url, ...JSON.parse(options) }); },
    httpAbort(id) { aborted.push(id); },
    onInited(sources) { assert.ok(JSON.parse(sources).wy); },
    onRequestResult(id, result) { results.push({ id, ...JSON.parse(result) }); },
    aesEncrypt(data, key, iv, mode) {
      const cipher = crypto.createCipheriv(mode === 'AES' ? 'aes-128-ecb' : 'aes-128-cbc', Buffer.from(key, 'base64'), iv ? Buffer.from(iv, 'base64') : null);
      return Buffer.concat([cipher.update(Buffer.from(data, 'base64')), cipher.final()]).toString('base64');
    },
    setTimeout() {}, clearTimeout() {}
  }
});
context.window = context;
vm.runInContext(runtime, context);
async function main() {
  // Header casing, form encoding, JSON string semantics and binary POST bytes.
  vm.runInContext(`
    lx.request('https://example.test/form', {method:'post', form:{a:'中文 &'}, headers:{'content-type':'application/x-www-form-urlencoded'}}, () => {});
    lx.request('https://example.test/json', {method:'post', body:'text', headers:{'Content-Type':'application/json'}}, () => {});
    lx.request('https://example.test/bytes', {method:'post', body:new Uint8Array([0,128,255])}, () => {});
  `, context);
  assert.equal(requests[0].body, 'a=%E4%B8%AD%E6%96%87%20%26');
  assert.equal(Object.keys(requests[0].headers).length, 1);
  assert.equal(requests[1].body, '"text"');
  assert.equal(requests[2].bodyBase64, Buffer.from([0,128,255]).toString('base64'));

  vm.runInContext(`
    globalThis.received = null;
    lx.request('https://example.test/binary', {binary:true}, (err, resp, body) => { if (err) throw err; received = Array.from(body); });
  `, context);
  context.__neri_httpCallback(JSON.stringify({requestId:requests.at(-1).id,response:{statusCode:200,binary:true,body:'AID/'}}));
  assert.deepEqual(Array.from(context.received), [0,128,255]);
  assert.deepEqual(Array.from(vm.runInContext(`lx.utils.buffer.bufToString(new Uint8Array([0,128,255]), 'binary')`, context)), [0,128,255]);
  vm.runInContext(`lx.request('https://example.test/scalar', {}, (err, resp, body) => { received = body; });`, context);
  context.__neri_httpCallback(JSON.stringify({requestId:requests.at(-1).id,response:{statusCode:200,body:' 42 '}}));
  assert.equal(context.received, 42);
  vm.runInContext(`var abort = lx.request('https://example.test/abort', {}, () => { throw Error('aborted callback'); }); abort(); abort();`, context);
  assert.equal(aborted.length, 1);
  context.__neri_httpCallback(JSON.stringify({requestId:aborted[0],response:{statusCode:200,body:'{}'}}));

  // Script initialization and asynchronous musicUrl dispatch through the real runtime.
  await vm.runInContext(`
    lx.on(lx.EVENT_NAMES.request, async ({source, action, info}) => {
      if (source !== 'wy' || action !== 'musicUrl' || info.musicInfo.songmid !== '123' || info.type !== '320k') throw Error('bad payload');
      return new Promise((resolve, reject) => lx.request('https://example.test/resolve', {}, (err, resp, body) => err ? reject(err) : resolve(body.url)));
    });
    lx.send(lx.EVENT_NAMES.inited, {sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['320k']}}});
  `, context);
  context.__neri_invoke(JSON.stringify({callId:'music',source:'wy',action:'musicUrl',info:{type:'320k',musicInfo:{songmid:'123'}}}));
  context.__neri_httpCallback(JSON.stringify({requestId:requests.at(-1).id,response:{statusCode:200,body:'{"url":"https://example.test/song.flac"}'}}));
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(results.at(-1), {id:'music',ok:true,url:'https://example.test/song.flac'});
  assert.equal(context.lx.utils.crypto.md5('中文'), crypto.createHash('md5').update(encodeURIComponent('中文')).digest('hex'));
  const encrypted = vm.runInContext(`lx.utils.buffer.bufToString(lx.utils.crypto.aesEncrypt('text','aes-128-cbc','1234567890123456','0102030405060708'),'hex')`, context);
  const cipher = crypto.createCipheriv('aes-128-cbc', '1234567890123456', '0102030405060708');
  assert.equal(encrypted, Buffer.concat([cipher.update('text'),cipher.final()]).toString('hex'));
  console.log('PASS: LX runtime initialization, musicUrl, HTTP, binary, abort, MD5 and AES contracts');
}
main().catch(error => { console.error(error); process.exitCode = 1; });
