import test from 'node:test';
import assert from 'node:assert/strict';
import {routeColor, contrastInk, sourceColors, badgeColors} from '../src/operatorColors.ts';
import {pointData} from '../src/mapOverlays.ts';
test('valid published colors override the source fallback; invalid colors are never inserted into CSS',()=>{
 assert.equal(routeColor('tub','BUS','ffcc00'),'#ffcc00');
 assert.equal(routeColor('cp','RAIL','null'),sourceColors.cp);
 assert.equal(routeColor('__proto__','BUS','javascript:bad'),'#08734c');
 assert.equal(new Set(Object.values(sourceColors)).size,8);
});
test('badges choose contrasting text for light and dark colors',()=>{
 assert.equal(contrastInk('#ffffff'),'#111820');
 assert.equal(contrastInk('#000000'),'#ffffff');
 assert.deepEqual(badgeColors('tub','BUS','FFFF00'),{backgroundColor:'#ffff00',color:'#111820'});
});
test('known GPS sources keep distinct icon identities; estimates remain separate',()=>{
 const row={latitude:41.5,longitude:-8.4,timestamp:1000,tipo:'GPS_REAL',modo:'BUS'};
 const result=pointData([{...row,fonte:'tub'},{...row,fonte:'ave'},{...row,fonte:'gmr'}],true,1000);
 assert.deepEqual(result.features.map(f=>f.properties.icon),['live-bus','live-bus-ave','live-bus-gmr']);
});
