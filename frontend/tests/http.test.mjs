import test from 'node:test';
import assert from 'node:assert/strict';
import { api, ApiError } from '../src/http.ts';
globalThis.window = globalThis;
test('valid JSON succeeds and advertises JSON acceptance', async t => {
  t.mock.method(globalThis, 'fetch', async (_url, init) => {
    assert.equal(init.headers.get('Accept'), 'application/json');
    return Response.json({estado:'OK'});
  });
  assert.deepEqual(await api('/api/p2/consultar-operadores'), {estado:'OK'});
});
test('HTML with 200 is a protocol failure, not a raw JSON parser error', async t => {
  t.mock.method(globalThis, 'fetch', async () => new Response('<!doctype html>', {headers:{'content-type':'text/html'}}));
  await assert.rejects(api('/api/p2/consultar-operadores'), e=>e instanceof ApiError && e.kind==='protocol' && e.status===200);
});
test('malformed JSON is caught', async t => {
  t.mock.method(globalThis, 'fetch', async () => new Response('{', {headers:{'content-type':'application/json'}}));
  await assert.rejects(api('/api/p2/consultar-operadores'), e=>e instanceof ApiError && e.kind==='protocol');
});
test('204 remains valid without a body', async t => {
  t.mock.method(globalThis, 'fetch', async () => new Response(null, {status:204}));
  assert.equal(await api('/api/example'), null);
});
test('canonical mensagem and legacy descricao errors remain readable', async t => {
  for (const field of ['mensagem', 'descricao']) {
    t.mock.method(globalThis, 'fetch', async () => Response.json({[field]:'Falha de consulta'}, {status:503}));
    await assert.rejects(api('/api/p5/consultas'), e=>e instanceof ApiError && e.status===503 && e.message.includes('Falha de consulta'));
    t.mock.restoreAll();
  }
});
