import test from 'node:test';
import assert from 'node:assert/strict';
import { pointData, scheduledPointData, regionalView, bufferedArea, coversArea, retainVisibleStops, interpolateVehicles, animationDuration } from '../src/mapOverlays.ts';
test('valid stops and coordinates use longitude first',()=>{
  const result=pointData([{latitude:41.5,longitude:-8.4,nome:'Paragem',fonte:'tub'},{latitude:null,longitude:-8.4},{latitude:99,longitude:-8.4}]);
  assert.equal(result.features.length,1);
  assert.deepEqual(result.features[0].geometry.coordinates,[-8.4,41.5]);
});
test('live positions exclude stale, future and simulated values',()=>{
  const now=1000, row={latitude:41.5,longitude:-8.4,tipo:'GPS_REAL',timestamp:995,fonte:'tub'};
  const result=pointData([row,{...row,timestamp:909},{...row,timestamp:1121},{...row,tipo:'SIMULADO'},{...row,timestamp:NaN}],true,now);
  assert.equal(result.features.length,1);
  assert.equal(result.features[0].properties.fonte,'tub');
});

test('vehicle pictograms use the published transport mode, not the operator name',()=>{
 const base={latitude:41.5,longitude:-8.4,tipo:'GPS_REAL',timestamp:995,id_viagem:'95_70'};
 const result=pointData([{...base,fonte:'future-bus',modo:'BUS'},{...base,fonte:'tub',modo:'RAIL'}],true,1000);
 assert.deepEqual(result.features.map(f=>f.properties.icon),['live-bus','live-generic']);
 assert.equal(result.features[0].properties.id_viagem,'95_70');
});
test('regional overview includes the five city centre anchors',()=>{
 const [[w,s],[e,n]]=regionalView;
 for(const [lon,lat] of [[-8.422,41.544],[-8.289,41.444],[-8.618,41.532],[-8.520,41.408],[-8.830,41.690]])
  assert.ok(lon>w&&lon<e&&lat>s&&lat<n);
});

test('buffer covers small pans and respects server area limit',()=>{
 const area={south:41.50,north:41.53,west:-8.45,east:-8.41};
 const buffered=bufferedArea(area);
 assert.ok(coversArea(buffered,area));
 assert.ok(coversArea(buffered,{...area,east:area.east+.005,west:area.west+.005}));
 assert.ok(!coversArea(buffered,{...area,east:area.east+.05,west:area.west+.05}));
 const broad=bufferedArea({south:41.3,north:41.69,west:-8.8,east:-8.41});
 assert.ok(broad.north-broad.south<=.4&&broad.east-broad.west<=.4);
});
test('truncated stop updates retain visible old stops without duplicates',()=>{
 const area={south:41.50,north:41.53,west:-8.45,east:-8.41};
 const a={id:'a',nome:'A',fonte:'tub',latitude:41.51,longitude:-8.43};
 const b={...a,id:'b',nome:'B',longitude:-8.42};
 const c={...a,id:'c',latitude:41.55};
 const before=pointData([a,b,c]), next=pointData([a]);
 assert.deepEqual(retainVisibleStops(before,next,area).features.map(f=>f.properties.id_paragem),['a','b']);
});
const gps={id:'bus-1',id_viagem:'trip-1',fonte:'tub',tipo:'GPS_REAL',timestamp:995,latitude:41.5,longitude:-8.4};
const before=pointData([gps],true,1000);
const target=(changes)=>pointData([{...gps,timestamp:1005,longitude:-8.399,...changes}],true,1010);
test('interpolation moves only between the two received GPS samples',()=>{
 const next=target({});
 assert.deepEqual(interpolateVehicles(before,next,0).features[0].geometry.coordinates,[-8.4,41.5]);
 assert.ok(Math.abs(interpolateVehicles(before,next,.5).features[0].geometry.coordinates[0]-(-8.3995))<1e-10);
 assert.deepEqual(interpolateVehicles(before,next,1.5),next);
 assert.equal(before.features[0].geometry.coordinates[0],-8.4);
});
test('no animation for changed identity, trip, timestamp or implausible jump',()=>{
 for(const changes of [{id:'bus-2'},{fonte:'other'},{id_viagem:'trip-2'},{timestamp:995},{timestamp:1035},{longitude:-8.2}]){
  const next=target(changes);
  assert.deepEqual(interpolateVehicles(before,next,.5),next);
 }
 assert.equal(interpolateVehicles(before,pointData([],true),.5).features.length,0);
});

test('motion duration adapts to fresh GPS interval without extrapolation',()=>{
 assert.equal(animationDuration(before,target({})),9500);
 assert.equal(animationDuration(before,target({timestamp:998})),3000);
 assert.equal(animationDuration(before,target({longitude:-8.4})),0);
 assert.equal(animationDuration(before,target({timestamp:995})),0);
 assert.equal(animationDuration(before,target({longitude:-8.2})),0);
});

test('scheduled estimates are a distinct overlay and never accepted as GPS',()=>{
 const row={...gps,tipo:'POSICAO_PROGRAMADA_ESTIMADA',destino:'Destino'};
 assert.equal(pointData([row],true,1000).features.length,0);
 const estimated=scheduledPointData([row,gps,{...row,latitude:NaN}]);
 assert.equal(estimated.features.length,1);
 assert.equal(estimated.features[0].properties.icon,'scheduled-bus');
 assert.equal(estimated.features[0].properties.nome,'Posição programada estimada');
});
