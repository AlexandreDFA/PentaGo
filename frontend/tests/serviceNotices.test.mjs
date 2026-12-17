import {test} from 'node:test';
import assert from 'node:assert/strict';
import {matchesNotice} from '../src/serviceNotices.ts';
const fixed={feed_id:'tub',id_viagem:'43_337',data_servico:'20261215',horario_fixo:true};
test('matches native MOTIS trip IDs without confusing operators or days',()=>{
 assert.equal(matchesNotice('20261215_09:05_tub_43_337',fixed),true);
 assert.equal(matchesNotice('20261215_09:05_cp_43_337',fixed),false);
 assert.equal(matchesNotice('20261216_09:05_tub_43_337',fixed),false);
 assert.equal(matchesNotice('20261215_09:05_tub_43_3370',fixed),false);
});
test('requires a precise instance for frequency trips and respects extended times',()=>{
 const frequency={...fixed,horario_fixo:false};
 assert.equal(matchesNotice('20261215_09:05_tub_43_337',frequency),false);
 assert.equal(matchesNotice('20261215_25:05_tub_43_337',{...frequency,hora_inicio:'25:05:00'}),true);
 assert.equal(matchesNotice('20261215_25:06_tub_43_337',{...frequency,hora_inicio:'25:05:00'}),false);
});
