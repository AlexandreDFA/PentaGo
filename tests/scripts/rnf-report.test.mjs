import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,mkdirSync,writeFileSync,readFileSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {spawnSync} from 'node:child_process';
delete process.env.NODE_TEST_CONTEXT;
function fixture(checks=[]){const dir=mkdtempSync(join(tmpdir(),'pentago-rnf-'));writeFileSync(join(dir,'checks.jsonl'),checks.map(v=>JSON.stringify(v)).join('\n'));writeFileSync(join(dir,'revision.txt'),'fixture');return dir;}
function run(dir){const result=spawnSync(process.execPath,['scripts/verify-rnf.mjs','--offline','--directory',dir],{encoding:'utf8'});assert.equal(result.status,0,result.stderr);return JSON.parse(readFileSync(join(dir,'relatorio-rnf.json'),'utf8'));}
test('all 35 requirements are reported and absent proof never becomes compliance',()=>{
 const dir=fixture();try{const report=run(dir);assert.equal(report.requirements.length,35);assert.ok(report.requirements.every(r=>r.status==='PENDENTE'));assert.match(readFileSync(join(dir,'relatorio-rnf.html'),'utf8'),/RNF35/);}finally{rmSync(dir,{recursive:true,force:true});}
});
test('successful command without executed JUnit cases is not evidence',()=>{
 const dir=fixture([{name:'java-tests',status:'PASS'}]);try{
  mkdirSync(join(dir,'junit'));writeFileSync(join(dir,'junit','empty.xml'),'<testsuite name="pt.uminho.pentago.ConfigurableScopeTest" tests="0" errors="0" failures="0" skipped="0"></testsuite>');
  assert.equal(run(dir).requirements[23].status,'PENDENTE');
 }finally{rmSync(dir,{recursive:true,force:true});}
});
test('a passing scope test verifies its declared scenario; TLS without all layers remains partial',()=>{
 const dir=fixture([{name:'java-tests',status:'PASS'},{name:'transport-tls',status:'PASS'}]);try{
  mkdirSync(join(dir,'junit'));writeFileSync(join(dir,'junit','scope.xml'),'<testsuite name="pt.uminho.pentago.ingestion.preparation.ConfigurableScopeTest" tests="3" errors="0" failures="0" skipped="0"></testsuite>');
  const report=run(dir);assert.equal(report.requirements[23].status,'VERIFICADO');assert.equal(report.requirements[21].status,'PARCIAL');
 }finally{rmSync(dir,{recursive:true,force:true});}
});
test('a failed requirement test is explicitly reported as failed',()=>{
 const dir=fixture([{name:'java-tests',status:'FAIL'}]);try{
  mkdirSync(join(dir,'junit'));writeFileSync(join(dir,'junit','scope.xml'),'<testsuite name="pt.uminho.pentago.ingestion.preparation.ConfigurableScopeTest" tests="3" errors="0" failures="1" skipped="0"></testsuite>');
  const process=spawnSync(globalThis.process.execPath,['scripts/verify-rnf.mjs','--offline','--directory',dir],{encoding:'utf8'});
  assert.equal(process.status,1,process.stderr);
  assert.equal(JSON.parse(readFileSync(join(dir,'relatorio-rnf.json'),'utf8')).requirements[23].status,'FALHOU');
 }finally{rmSync(dir,{recursive:true,force:true});}
});
