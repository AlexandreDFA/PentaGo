import {test} from 'node:test';
import assert from 'node:assert/strict';
import {prepareVehicleMotion,motionDistance,motionPoint,queueVehicleMotion} from '../src/vehicleMotion.ts';
const points=[[0,0],[.01,0]];
const previous={point:[.001,0],timestamp:100};
const observed={point:[.002,0],timestamp:115};
const longitude=(plan,now)=>motionPoint(plan,motionDistance(plan,now))[0];
test('motion interpolates confirmed GPS without extrapolating or speeding through a catch-up',()=>{
 const plan=prepareVehicleMotion(points,observed,120,previous);assert.ok(plan);
 assert.deepEqual(motionPoint(plan,motionDistance(plan,120)),previous.point);
 assert.ok(Math.abs(longitude(plan,127.5)-.0015)<1e-10);
 assert.ok(Math.abs(longitude(plan,135)-.002)<1e-10);
 assert.equal(motionDistance(plan,160),plan.end);
 assert.equal(motionDistance(plan,205),null);
});
test('off-route, reversed, expired and missing observations stay on real GPS',()=>{
 for(const change of [{point:[.001,.01]},{timestamp:0},{point:[0,0]}]) assert.equal(prepareVehicleMotion(points,{...observed,...change},120,previous),null);
 assert.equal(prepareVehicleMotion(points,observed,120),null);
 assert.equal(prepareVehicleMotion([],observed,120,previous),null);
 assert.equal(prepareVehicleMotion(points,{...observed,timestamp:200},200,previous),null);
});
test('ambiguous overlapping geometry is never interpolated',()=>{
 assert.equal(prepareVehicleMotion([[0,0],[.01,0],[0,0],[.01,0]],observed,120,previous),null);
});
test('a stationary update does not cancel an unfinished movement and is a timed hold',()=>{
 const first=prepareVehicleMotion(points,observed,120,previous);
 let queue=queueVehicleMotion([],first,120);
 const stationary=prepareVehicleMotion(points,{...observed,timestamp:130},130,observed);assert.ok(stationary);
 queue=queueVehicleMotion(queue,stationary,130);
 assert.equal(queue.length,2);
 assert.equal(queue[0].receivedAt,130);
 assert.equal(queue[1].receivedAt,145);
 assert.ok(longitude(queue[0],132)<.0012);
 assert.equal(queue[1].speed,0);
 assert.ok(Math.abs(longitude(queue[1],160)-.002)<1e-10);
});
test('10-second polling and 15-second GPS updates play in order without restarting active segments',()=>{
 let queue=queueVehicleMotion([],prepareVehicleMotion(points,observed,120,previous),120);
 const third={point:[.003,0],timestamp:130};
 queue=queueVehicleMotion(queue,prepareVehicleMotion(points,third,130,observed),130);
 const fourth={point:[.004,0],timestamp:145};
 queue=queueVehicleMotion(queue,prepareVehicleMotion(points,fourth,150,third),150);
 assert.deepEqual(queue.map(p=>p.receivedAt),[130,145,160]);
 assert.deepEqual(queueVehicleMotion(queue,queue[0],151),queue);
 let last=0;
 for(let t=130;t<=175;t+=.5){
  while(queue.length>1&&t>=queue[0].receivedAt+queue[0].duration)queue.shift();
  const lon=longitude(queue[0],t);assert.ok(lon>=last);assert.ok(lon<=.004000001);last=lon;
 }
 assert.ok(Math.abs(last-.004)<1e-10);
});
test('GPS after a stop can be interpolated without a speculative next-stop or heading check',()=>{
 const atStop={...observed,timestamp:130};
 const plan=prepareVehicleMotion(points,{point:[.003,0],timestamp:145},155,atStop);assert.ok(plan);
 assert.ok(Math.abs(longitude(plan,170)-.003)<1e-10);
});
