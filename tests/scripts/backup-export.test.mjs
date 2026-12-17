import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,mkdirSync,writeFileSync,readFileSync,existsSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {spawnSync} from 'node:child_process';
delete process.env.NODE_TEST_CONTEXT;

for(const mode of ['same-machine','unknown-host','copy-failure','success'])test(`backup export ${mode}`,()=>{
 const root=mkdtempSync(join(tmpdir(),'pentago-export-')),backup=join(root,'backup'),bin=join(root,'bin');
 mkdirSync(backup);mkdirSync(bin);
 try{
  for(const name of ['databases.sql.gz','artifacts.tar.gz','configuration.tar.gz','manifest.txt','COMPLETE'])writeFileSync(join(backup,name),'synthetic fixture\n');
  const hashes=spawnSync('sha256sum',['databases.sql.gz','artifacts.tar.gz','configuration.tar.gz','manifest.txt'],{cwd:backup,encoding:'utf8'});
  assert.equal(hashes.status,0);writeFileSync(join(backup,'SHA256SUMS'),hashes.stdout);
  writeFileSync(join(bin,'getent'),'#!/bin/sh\necho "192.0.2.10 STREAM simulated.invalid"\n',{mode:0o700});
  writeFileSync(join(bin,'hostname'),'#!/bin/sh\necho "192.0.2.20"\n',{mode:0o700});
  writeFileSync(join(bin,'ssh'),`#!/bin/bash
set -euo pipefail
if [[ "$MOCK_MODE" == unknown-host ]]; then exit 255; fi
command="\${!#}"
if [[ "$command" == *'sha256sum /etc/machine-id'* ]]; then
 if [[ "$MOCK_MODE" == same-machine ]]; then sha256sum /etc/machine-id /proc/sys/kernel/random/boot_id
 else printf '%064d  /etc/machine-id\\n%064d  /proc/sys/kernel/random/boot_id\\n' 1 2; fi
 exit
fi
if [[ "$MOCK_MODE" == copy-failure ]]; then cat >/dev/null; exit 1; fi
mkdir "$MOCK_REMOTE"
tar -C "$MOCK_REMOTE" -xf -
cd "$MOCK_REMOTE"
sha256sum --strict -c SHA256SUMS
test -f COMPLETE
`,{mode:0o700});
  const run=spawnSync('bash',[resolve('scripts/backup-export.sh'),backup,'tester@simulated.invalid:/backup/new'],{encoding:'utf8',env:{...process.env,PATH:bin+':'+process.env.PATH,MOCK_MODE:mode,MOCK_REMOTE:join(root,'remote')}});
  if(mode==='success')assert.equal(run.status,0,run.stderr);else assert.notEqual(run.status,0,run.stderr);
  assert.equal(existsSync(join(backup,'EXTERNAL_VERIFIED')),mode==='success');
  if(mode==='success')assert.match(readFileSync(join(backup,'EXTERNAL_VERIFIED'),'utf8'),/verification=remote SHA256SUMS/);
 }finally{rmSync(root,{recursive:true,force:true});}
});
