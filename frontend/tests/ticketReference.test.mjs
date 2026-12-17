import {test} from 'node:test';
import assert from 'node:assert/strict';
import {validPurchaseReference,ticketNeedsRefresh} from '../src/ticketPresentation.ts';
test('wallet links accept the P8 identifier grammar and reject injected parameters',()=>{
 for(const id of ['a2620c5e-ee17-4294-994c-90e94c2c6b3c','CMP-IT-1','CMP:IT-1'])assert.equal(validPurchaseReference(id),true);
 for(const id of [null,'','x'.repeat(81),'id&account=other','<script>','x/y'])assert.equal(validPurchaseReference(id),false);
});
test('wallet follows pending payment, issuance and email independently of translated labels',()=>{
 assert.equal(ticketNeedsRefresh({estado_compra:'PENDENTE'}),true);
 assert.equal(ticketNeedsRefresh({estado_compra:'APROVADO',estado_bilhete:null}),true);
 assert.equal(ticketNeedsRefresh({estado_compra:'APROVADO',estado_bilhete:'EMITIDO'}),true);
 for(const estado_bilhete of ['ENVIADO','ENVIO_FALHADO'])assert.equal(ticketNeedsRefresh({estado_compra:'APROVADO',estado_bilhete}),false);
 assert.equal(ticketNeedsRefresh({estado_compra:'RECUSADO'}),false);
});
