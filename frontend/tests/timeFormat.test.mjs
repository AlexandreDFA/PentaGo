import test from 'node:test';
import assert from 'node:assert/strict';
import {formatClock,formatServiceTime} from '../src/timeFormat.ts';
test('seconds are hidden, not rounded, and service-day rollover is visible',()=>{
 assert.equal(formatServiceTime('07:33:30'),'07:33');
 assert.equal(formatServiceTime(86400+60),'00:01 (+1 dia)');
 assert.equal(formatServiceTime('48:05:15'),'00:05 (+2 dias)');
 assert.equal(formatServiceTime(''), '—');
 assert.equal(formatServiceTime(-1), '—');
 assert.equal(formatServiceTime('18:60:00'), '—');
});
test('clock is regional, including summer time and invalid dates',()=>{
 assert.equal(formatClock('2026-07-01T10:32:45Z'),'11:32');
 assert.equal(formatClock('2026-12-11T19:14:04Z'),'19:14');
 assert.equal(formatClock('invalid'),'—');
});
import {lisbonInput,lisbonInstant,departureCutoff} from '../src/timeFormat.ts';
test('regional time inputs preserve daylight saving and refuse nonexistent local times',()=>{
 assert.equal(lisbonInput('2026-07-01T10:32:45Z'),'2026-07-01T11:32');
 assert.equal(lisbonInstant('2026-07-01T11:32'),'2026-07-01T10:32:00.000Z');
 assert.equal(lisbonInstant('2026-12-11T19:14'),'2026-12-11T19:14:00.000Z');
 assert.equal(lisbonInstant('2026-03-29T01:30'),null);
 assert.equal(lisbonInstant('2026-10-25T01:30'),'2026-10-25T00:30:00.000Z');
 assert.equal(lisbonInstant(''),null);
});
test('departure cutoff is in service-day seconds and retains after-midnight semantics',()=>{
 assert.equal(departureCutoff('19:14'),69240);
 assert.equal(departureCutoff('00:15',true),87300);
 assert.throws(()=>departureCutoff('24:00'));
 assert.throws(()=>departureCutoff('12:60'));
});

import {departureCountdown} from '../src/timeFormat.ts';
test('countdowns use absolute departures and never imply past or unknown times are imminent',()=>{
 const now=Date.parse('2026-12-11T20:00:00Z');
 assert.equal(departureCountdown('2026-12-11T20:03:30Z',now),'4 min');
 assert.equal(departureCountdown('2026-12-11T20:00:00Z',now),'Agora');
 assert.equal(departureCountdown('2026-12-11T19:59:59Z',now),undefined);
 assert.equal(departureCountdown('2026-12-11T21:00:01Z',now),undefined);
 assert.equal(departureCountdown('20:05:00',now),undefined);
});
