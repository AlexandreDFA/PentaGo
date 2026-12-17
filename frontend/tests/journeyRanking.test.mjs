import { test } from 'node:test';
import assert from 'node:assert/strict';
import { rankJourneys, leadingJourney, parseQuote, pendingQuotes, collectQuotes } from '../src/journeyRanking.ts';
const journey = (id, arrival, duration, walk, transfers, mode='BUS') => ({id_percurso:id,hora_chegada:`2026-12-11T${arrival}:00Z`,duracao_segundos:duration,distancia_pe:walk,numero_transbordos:transfers,etapas:[{modo:mode}]});
const rows = [journey('a','15:00',3600,800,0),journey('b','15:15',2700,200,1),journey('c','15:30',1200,null,0),journey('d','15:40',4000,4000,0,'WALK')];
const q = {a:parseQuote({preco_estimado:2.5,moeda:'EUR'}),b:parseQuote({preco_estimado:1.55,moeda:'EUR'}),c:parseQuote({preco_estimado:null,moeda:null}),d:parseQuote({preco_estimado:0,moeda:'EUR'})};
test('earliest arrival is not minimum duration',()=>{assert.equal(leadingJourney(rows,'arrival',q),'a');assert.equal(leadingJourney(rows,'duration',q),'c');});
test('walking: unknown distance is never treated as zero',()=>{assert.equal(leadingJourney(rows,'walking',q),'b');assert.equal(rankJourneys(rows,'walking',q).at(-1).id_percurso,'c');});
test('transfers: ties use earlier arrival',()=>assert.equal(leadingJourney(rows,'transfers',q),'a'));
test('price: only confirmed EUR transit quotes, not walking-only or unknown',()=>{assert.deepEqual(rankJourneys(rows,'price',q).map(x=>x.id_percurso),['b','a','c','d']);assert.equal(leadingJourney(rows,'price',{}),undefined);assert.equal(leadingJourney(rows,'price',{a:parseQuote({preco_estimado:1,moeda:'USD'})}),undefined);});
test('quote: null, negative and invalid currency are rejected',()=>{assert.equal(parseQuote({preco_estimado:null,moeda:'EUR'}).state,'unknown');assert.equal(parseQuote({preco_estimado:-1,moeda:'EUR'}).state,'unknown');assert.equal(parseQuote({preco_estimado:3,moeda:'?'}).state,'unknown');});
test('ranking does not mutate the search response',()=>{rankJourneys(rows,'duration',q);assert.deepEqual(rows.map(x=>x.id_percurso),['a','b','c','d']);});

test('automatic quote queue excludes walking, duplicates and completed quotes',()=>{
  assert.deepEqual(pendingQuotes([...rows,rows[1]], {a:q.a}).map(x=>x.id_percurso),['b','c']);
});
test('automatic quote queue is sequential and continues after ordinary failures',async()=>{
  let inFlight=0, maximum=0; const saved=[];
  await collectQuotes(rows.slice(0,3),new AbortController().signal,async j=>{
    maximum=Math.max(maximum,++inFlight);
    await new Promise(resolve=>setTimeout(resolve,2));
    inFlight--;
    if(j.id_percurso==='b')throw Error('temporary');
    return q[j.id_percurso];
  },(id,quote)=>saved.push([id,quote.state]),()=>false);
  assert.equal(maximum,1);assert.deepEqual(saved,[['a','known'],['b','error'],['c','unknown']]);
});
test('cancelled quote never publishes a late result or starts another request',async()=>{
  const controller=new AbortController(), asked=[], saved=[];
  await collectQuotes(rows,controller.signal,async j=>{
    asked.push(j.id_percurso);controller.abort();return q.a;
  },(id)=>saved.push(id),()=>false);
  assert.deepEqual(asked,['a']);assert.deepEqual(saved,[]);
});
test('session error stops the automatic quote queue',async()=>{
  const asked=[], saved=[];
  await collectQuotes(rows,new AbortController().signal,async j=>{
    asked.push(j.id_percurso);throw Error('session');
  },(id,quote)=>saved.push([id,quote.state]),()=>true);
  assert.deepEqual(asked,['a']);assert.deepEqual(saved,[['a','error']]);
});
