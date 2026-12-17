import {test} from 'node:test';
import assert from 'node:assert/strict';
import {ticketPresentation} from '../src/ticketPresentation.ts';
import {validationPresentation} from '../src/validationPresentation.ts';
import {prepareVehicleMotion} from '../src/vehicleMotion.ts';
test('email pending or failed never undoes issuance',()=>{
 for(const state of ['EMITIDO','ENVIADO','ENVIO_FALHADO'])assert.equal(ticketPresentation(state).ticket,'Emitido');
 assert.equal(ticketPresentation('EMITIDO').email,'Pendente');assert.equal(ticketPresentation('ENVIO_FALHADO').email,'Não enviado');
});
test('interpolation requires unambiguous forward GPS observations',()=>{
 const points=[[0,0],[.01,0]],current={point:[.002,0],timestamp:130,speed:5,nextStop:2},previous={point:[.001,0],timestamp:100};
 assert.ok(prepareVehicleMotion(points,current,130,previous));
 assert.equal(prepareVehicleMotion(points,current,130,{...previous,point:[.003,0]}),null);
});
test('operational validator notices remain prominent while cosmetic notices are technical',()=>{
 assert.equal(validationPresentation('stop_without_stop_time').technical,false);
 assert.equal(validationPresentation('fast_travel_between_stops').technical,false);
 assert.equal(validationPresentation('stop_name_not_mixed_case').technical,true);
});
