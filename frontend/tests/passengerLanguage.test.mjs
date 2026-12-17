import test from 'node:test';
import assert from 'node:assert/strict';
import { t, setLanguage, getLanguage, passengerLocale, subscribeLanguage } from '../src/i18n.ts';
import {english} from '../src/english.ts';
import {operatorWebsite} from '../src/operatorWebsite.ts';

test('passenger language switches without translating published names or identifiers',()=>{
 let updates=0;const unsubscribe=subscribeLanguage(()=>updates++);
 try{
  assert.equal(getLanguage(),'pt');assert.equal(t('Origem'),'Origem');
  setLanguage('en');assert.equal(t('Origem'),'Origin');assert.equal(passengerLocale(),'en-GB');
  assert.equal(t('Braga · Linha 12'),'Braga · Linha 12');assert.equal(t('tub_43_337'),'tub_43_337');
  assert.equal(t('constructor'),'constructor');assert.equal(t('__proto__'),'__proto__');
  assert.equal(t('Ver {0} {1}',3,t('alternativas')),'View 3 alternatives');
  assert.equal(t('Partida a partir das {0} · {1}','09:30','16/12/2026'),'Departure from 09:30 · 16/12/2026');
  assert.equal(t('Atraso comunicado: 60 segundos'),'Reported delay: 60 seconds');
  setLanguage('pt');assert.equal(t('Signed in.'),'Sessão iniciada.');assert.equal(updates,2);
 }finally{setLanguage('pt');unsubscribe();}
});
test('translated messages preserve every interpolation placeholder',()=>{
 const fields=s=>[...s.matchAll(/\{\d+\}/g)].map(m=>m[0]).sort();
 for(const [pt,en] of Object.entries(english))assert.deepEqual(fields(en),fields(pt),pt);
});
test('operator links accept only external HTTP URLs without credentials',()=>{
 assert.equal(operatorWebsite('https://www.tub.pt/'),'https://www.tub.pt/');
 for(const invalid of ['javascript:alert(1)','data:text/html,test','//evil.test','https://user:password@evil.test',null,'not a url'])assert.equal(operatorWebsite(invalid),undefined);
});
