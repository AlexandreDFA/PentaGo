import {test} from 'node:test';
import assert from 'node:assert/strict';
import {canManageData} from '../src/accountNavigation.ts';

test('only server account roles GESTOR and ADMINISTRADOR show Dados',()=>{
  assert.equal(canManageData({papel:'GESTOR'}),true);
  assert.equal(canManageData({papel:'ADMINISTRADOR'}),true);
  for(const account of [null,undefined,{}, {papel:'PASSAGEIRO'}, {papel:'gestor'}, {papel:'ROLE_GESTOR'}, {papel:'UNKNOWN'}]) assert.equal(canManageData(account),false);
});
