import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,mkdirSync,readFileSync,writeFileSync,copyFileSync,rmSync,readdirSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {spawnSync} from 'node:child_process';
delete process.env.NODE_TEST_CONTEXT;
const base=readFileSync('infrastructure/kubernetes/base/resources.yaml','utf8').split(/^---\s*$/m).map(s=>JSON.parse(s));
const worker=structuredClone(base.find(r=>r.kind==='Deployment'&&r.metadata.name==='ingestion'));worker.metadata.name='ingestion-workers';
const desired={apiVersion:'v1',kind:'List',items:[...base,worker]};
const fixtureCode=String.raw`#!/usr/bin/env node
const fs=require('fs');const args=process.argv.slice(2),cmd=require('path').basename(process.argv[1]);
const patchIndex=args.indexOf('--patch-file');const patch=patchIndex<0?undefined:JSON.parse(fs.readFileSync(args[patchIndex+1],'utf8'));
const pwArg=args.find(a=>a.startsWith('--from-file=password='));
const passwordBytes=pwArg?fs.readFileSync(pwArg.slice('--from-file=password='.length),'utf8'):undefined;
fs.appendFileSync(process.env.TEST_LOG,JSON.stringify({cmd,args,patch,passwordBytes})+'\n');
if(cmd==='git'){
 if(args[0]==='rev-parse')console.log(args.includes('--short')?'cafef00':process.env.TEST_GIT_REV??'a'.repeat(40));
 if(args[0]==='diff'&&process.env.TEST_APP_CHANGED==='true')process.exit(1);
 process.exit(0);
}
if(cmd==='docker'||cmd==='k3d')process.exit(0);
const desired=JSON.parse(fs.readFileSync(process.env.TEST_DESIRED,'utf8'));
if(args[0]==='kustomize'){console.log(JSON.stringify(desired));process.exit(0);}
if(args[0]==='create') {console.log(args.includes('json')?(process.env.TEST_CREATE_LIST==='true'?JSON.stringify(desired):desired.items.map(item=>JSON.stringify(item)).join('\n')):'apiVersion: v1\nkind: List\nitems: []');process.exit(0);}
if(args[0]==='apply'){fs.readFileSync(0);process.exit(0);}
if(args[0]==='patch'&&args[1]==='deployment/mailpit')fs.writeFileSync(process.env.TEST_STATE,'mail-tls');
if(args[0]==='patch'&&args[1]==='deployment/motis-a123')fs.writeFileSync(process.env.TEST_STATE+'-motis','motis-tls');
if(args[0]==='patch'&&args[1]==='deployment/account-api'){
 fs.writeFileSync(process.env.TEST_STATE+'-account','account-tls');
 if(process.env.TEST_INTERRUPT_BEFORE_APPS==='true'){
  console.error('Simulated interruption before application rollout');process.exit(1);
 }
}
if(args[0]==='get') {
 if(args[1]==='secret')process.exit(1);
 if(args[1]==='statefulset/mysql')console.log(JSON.stringify({spec:{template:{spec:{containers:[{args:['--innodb-buffer-pool-size=4G','--max-connections=80','--local-infile=OFF']}]}}}}));
 else if(args[1]==='deployments')console.log(JSON.stringify({items:[{metadata:{name:'motis-a123'}}]}));
 else if(args[1]==='deployment'&&args[2]==='mailpit')console.log(fs.existsSync(process.env.TEST_STATE)?'/mail/mailpit.db':'/tmp/mailpit.db');
 else if(args[1]==='deployment/ingestion')console.log(args.some(a=>a.includes('PENTAGO_SCHEDULE_ENABLED'))?'true':'');
 else if(args[1]==='deployment/account-api')console.log(fs.existsSync(process.env.TEST_STATE+'-account')?'true':'');
 else if(args[1]==='deployment/motis-a123')console.log(JSON.stringify({spec:{template:{spec:{containers:[{name:'motis',args:['server','-d','/artifacts/builds/a123/data']},...(fs.existsSync(process.env.TEST_STATE+'-motis')?[{name:'transport-tls'}]:[])]}}}}));
 else console.log('{}');
 process.exit(0);
}
if(args[0]==='exec') {
 if(args.includes('deployment/ingestion')&&fs.existsSync(process.env.TEST_STATE+'-motis')){
  console.error('error: Internal error occurred: unable to upgrade connection: container not found ("ingestion")');process.exit(1);
 }
 const sql=args.find(a=>a.includes('SELECT'))??'';
 if(sql.includes('flyway_account_history'))console.log('5\n2');
 else if(sql.includes('COUNT'))console.log('0');
 else if(sql.includes('CONCAT_WS'))console.log('1|fixture-dataset|fixture-build');
 else if(args.includes('tar')&&args.includes('deployment/mailpit'))process.stdout.write('synthetic-native-mail-export');
 else if(args.includes('-i'))fs.readFileSync(0);
 process.exit(0);
}
process.exit(0);
`;
test('grouped TLS update resumes after infrastructure conversion without rebuilding or exporting mail twice',()=>{
 const root=mkdtempSync(join(tmpdir(),'pentago-security-update-'));
 try{
  for(const d of ['scripts','.tools','.local/install','.local/tls','apps/ingestion/target','apps/mobility-api/target','apps/account-api/target','apps/ticketing-api/target','frontend','infrastructure/docker','infrastructure/motis','infrastructure/kubernetes/overlays/server'])mkdirSync(join(root,d),{recursive:true});
  for(const script of ['update-functional.sh','enable-transport-security.sh','tls-secrets.sh','local-scope.sh'])copyFileSync('scripts/'+script,join(root,'scripts',script));
  writeFileSync(join(root,'.local/installation.env'),'PENTAGO_DEPLOYMENT_PROFILE=server\n');
  writeFileSync(join(root,'.local/tls/password'),'fixture-password\n');
  writeFileSync(join(root,'.local/install/kustomization.yaml'),'resources: []\nimages:\n'+['account-api','mobility-api','ticketing-api','ingestion','frontend'].map(n=>`  - name: pentago/${n}\n    newTag: old\n`).join('')+'patches:\nreplicas:\n  - name: ingestion\n    count: 0\n');
  writeFileSync(join(root,'infrastructure/motis/prepare-osm.sh'),'fixture');
  writeFileSync(join(root,'scripts/maven.sh'),'#!/usr/bin/env bash\nset -e\nfor app in account-api mobility-api ticketing-api ingestion; do printf fixture > apps/$app/target/$app-0.1.0-SNAPSHOT-exec.jar; done\nprintf maven >> "$TEST_LOG"\n',{mode:0o755});
  writeFileSync(join(root,'scripts/tls-certificates.sh'),'#!/usr/bin/env bash\nexit 0\n',{mode:0o755});
  const log=join(root,'calls.jsonl'),desiredPath=join(root,'desired.json');writeFileSync(log,'');writeFileSync(desiredPath,JSON.stringify(desired));
  for(const path of ['scripts/local-kubectl.sh','.tools/kubectl','.tools/k3d','scripts/docker','scripts/git'])writeFileSync(join(root,path),fixtureCode,{mode:0o755});
  if(process.env.TEST_JQ){
   writeFileSync(join(root,'scripts/jq'),'#!/bin/sh\nexec "$TEST_JQ" "$@"\n',{mode:0o755});
  }
  const testEnv={...process.env,PATH:join(root,'scripts')+':'+process.env.PATH,TEST_LOG:log,TEST_DESIRED:desiredPath,TEST_STATE:join(root,'infrastructure-state')};
  const run=spawnSync('bash',[...(process.env.TEST_TRACE?['-x']:[]),'scripts/update-functional.sh','--with-security'],{cwd:root,env:{...testEnv,TEST_INTERRUPT_BEFORE_APPS:'true'},encoding:'utf8',timeout:30000});
  assert.equal(run.status,1,run.stdout+'\n'+run.stderr);assert.match(run.stdout+'\n'+run.stderr,/Simulated interruption/);
  const raw=readFileSync(log,'utf8').replace('maven','');const calls=raw.split('\n').filter(Boolean).map(s=>JSON.parse(s));
  assert.equal(calls.filter(c=>c.cmd==='docker'&&c.args[0]==='build').length,5);
  assert.equal(calls.filter(c=>c.cmd==='docker'&&c.args[0]==='compose').length,1);
  assert.equal(readFileSync(log,'utf8').split('maven').length-1,1);
  assert.ok(calls.some(c=>c.args.includes('/mailpit')&&c.args.includes('dump')));
  assert.ok(calls.some(c=>c.args.includes('statefulset/mysql')&&c.args.includes('--patch-file')));
  const patches=calls.filter(c=>c.args[0]==='patch'&&c.args.includes('--patch-file')).map(c=>c.patch);
  // The actual patch files are retained for diagnosis and never include public origin/cookie changes.
  for(const patch of patches){
   const env=patch.spec?.template?.spec?.containers?.flatMap(c=>c.env??[])??[];
   assert.ok(!env.some(e=>['PENTAGO_PUBLIC_BASE_URL'].includes(e.name)));
  }
  assert.ok(!calls.some(c=>c.args.some(a=>/GRANT|DROP TABLE|DELETE FROM|simular-indisponibilidade|local-up/.test(a))));
  assert.ok(!/^replicas:/m.test(readFileSync(join(root,'.local/install/kustomization.yaml'),'utf8')));
  assert.ok(!calls.some(c=>c.args[0]==='set'&&c.args.includes('PENTAGO_SCHEDULE_ENABLED=true')));
  const update=join(root,'.local/functional-update',readdirSync(join(root,'.local/functional-update'))[0]);
  assert.equal(JSON.parse(readFileSync(join(update,'desired.json'),'utf8')).items.length,desired.items.length);
  assert.ok(!readdirSync(update).includes('COMPLETE'));
  const resumeEnv={...testEnv,TEST_GIT_REV:'b'.repeat(40),TEST_CREATE_LIST:'true'};
  const refused=spawnSync('bash',['scripts/update-functional.sh','--resume-security',update],{cwd:root,env:{...resumeEnv,TEST_APP_CHANGED:'true'},encoding:'utf8',timeout:30000});
  assert.equal(refused.status,1);assert.match(refused.stderr,/Fontes\/imagens diferentes/);
  const resumed=spawnSync('bash',['scripts/update-functional.sh','--resume-security',update],{cwd:root,env:resumeEnv,encoding:'utf8',timeout:30000});
  assert.equal(resumed.status,0,resumed.stdout+'\n'+resumed.stderr);
  const after=readFileSync(log,'utf8').replace('maven','').split('\n').filter(Boolean).map(s=>JSON.parse(s));
  assert.equal(after.filter(c=>c.cmd==='docker'&&c.args[0]==='build').length,5);
  assert.equal(readFileSync(log,'utf8').split('maven').length-1,1);
  assert.equal(after.filter(c=>c.args.includes('/mailpit')&&c.args.includes('dump')).length,1);
  assert.equal(after.filter(c=>c.args[0]==='exec'&&c.args.includes('deployment/ingestion')).length,calls.filter(c=>c.args[0]==='exec'&&c.args.includes('deployment/ingestion')).length);
  assert.ok(after.some(c=>c.args[0]==='set'&&c.args.includes('PENTAGO_SCHEDULE_ENABLED=true')));
  assert.equal(after.filter(c=>c.args[0]==='create'&&c.args.includes('pentago-tls-account-api')).at(-1)?.passwordBytes,'fixture-password');
  assert.ok(!calls.some(c=>c.args[0]==='rollout'&&c.args[1]==='restart'&&c.args.includes('deployment/account-api')));
  assert.ok(after.some(c=>c.args[0]==='rollout'&&c.args[1]==='restart'&&c.args.includes('deployment/account-api')));
  assert.ok(readdirSync(update).includes('COMPLETE'));
  for(const name of ['account-api','mobility-api','ticketing-api','ingestion','ingestion-workers','frontend']){
   const app=name==='ingestion-workers'?'ingestion':name;
   const patch=after.findLast(c=>c.args[0]==='patch'&&c.args[1]==='deployment/'+name&&c.patch?.spec?.template?.spec?.containers?.some(c=>c.name===app&&c.image));
   const container=patch?.patch.spec.template.spec.containers.find(c=>c.name===app);
   assert.match(container?.image??'',new RegExp(`^pentago/${app}:functional-cafef00-`));
   if(app==='ingestion')assert.equal(container.env.find(e=>e.name==='PENTAGO_VALIDATION_IMAGE').value,container.image);
  }
  assert.equal(readFileSync(join(update,'revision.txt'),'utf8').trim(),'a'.repeat(40));
  assert.equal(readFileSync(join(update,'resume-code-revision.txt'),'utf8').trim(),'b'.repeat(40));
 }finally{rmSync(root,{recursive:true,force:true});}
});
