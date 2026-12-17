import {test} from 'node:test';
import assert from 'node:assert/strict';
import {railService,variantLabel} from '../src/networkLabels.ts';
test('only known CP service codes receive service names',()=>{
 assert.equal(railService('cp','IC'),'Intercidades');
 assert.equal(railService('cp','AP'),'Alfa Pendular');
 assert.equal(railService('cp',''),undefined);
 assert.equal(railService('tub','IC'),undefined);
});
test('variant displays actual terminals and distinguishes repeated endpoint pairs',()=>{
 assert.equal(variantLabel({origem:'A',termino:'B',paragens:12,partidas:5}),'A → B · 12 paragens · 5 partidas');
 assert.equal(variantLabel({origem:'A',termino:'B',percurso_numero:2,paragens:15}),'A → B · Percurso 2 · 15 paragens');
 assert.equal(variantLabel({destino:'B',paragens:5}),'B · 5 paragens');
});

test('rail labels distinguish the commercial destination from the regional segment',()=>{
 assert.equal(variantLabel({origem:'Braga',termino:'Famalicão',destino:'Lisboa',paragens:2},true),'Braga → Famalicão · Destino: Lisboa · 2 paragens');
});

test('circular and rail labels omit redundant terminals but preserve distinct patterns',()=>{
 assert.equal(variantLabel({origem:'A',termino:'A',paragens:12,percurso_numero:2}),'Circular · A · Percurso 2 · 12 paragens');
 assert.equal(variantLabel({origem:'Braga',termino:'Porto',destino:'Porto',paragens:8},true),'Braga → Porto · 8 paragens');
});
