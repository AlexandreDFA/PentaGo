import {test} from 'node:test';
import assert from 'node:assert/strict';
import {tripPassageTime} from '../src/timeFormat.ts';

test('specific departure anchors passage times across midnight',()=>{
 assert.equal(tripPassageTime(87000,84600,'2026-12-11T23:30:00Z','2026-12-11'),'00:10 · 12/12/2026');
 assert.equal(tripPassageTime(85200,84600,'2026-12-11T23:30:00Z','2026-12-11'),'23:40');
 assert.equal(tripPassageTime(undefined,84600,'2026-12-11T23:30:00Z','2026-12-11'),'—');
});
test('passages keep the backend GTFS origin across a DST transition',()=>{
 assert.equal(tripPassageTime(9000,5400,'2026-03-29T00:30:00Z','2026-03-29'),'02:30');
});
