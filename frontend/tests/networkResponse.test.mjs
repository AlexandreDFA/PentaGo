import test from 'node:test';
import assert from 'node:assert/strict';
import {
  NETWORK_NOT_PUBLISHED,
  networkFailure,
  responseArray,
  responseObject,
} from '../src/networkResponse.ts';

test('unpublished transport network yields a friendly message instead of an empty result list',()=>{
  const response={estado:'ERRO',codigo:'SEM_VERSAO_VALIDA',dados:{}};
  assert.equal(networkFailure(response),NETWORK_NOT_PUBLISHED);
  assert.deepEqual(responseArray(response,'resultados'),[]);
  assert.equal(responseObject(response),null);
});
test('published transport responses expose data and keep domain errors',()=>{
  const response={estado:'OK',dados:{resultados:[{id:'1'}],mais:true}};
  assert.equal(networkFailure(response),'');
  assert.deepEqual(responseArray(response,'resultados'),[{id:'1'}]);
  assert.deepEqual(responseObject(response),response.dados);
  assert.equal(networkFailure({estado:'ERRO',mensagem:'Serviço ocupado'}),'Serviço ocupado');
  assert.deepEqual(responseArray(response,'ausente'),[]);
});
