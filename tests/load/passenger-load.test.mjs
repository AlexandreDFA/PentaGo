import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { spawn } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

for (const scenario of ['setup-failure', 'rate-limit', 'interrupt-body']) {
  test(`writes a complete bounded report on ${scenario}`, { timeout: 12000 }, async () => {
    const directory = await mkdtemp(join(tmpdir(), 'pentago-load-'));
    const report = join(directory, 'report.json');
    let child;
    const server = createServer((request, response) => {
      if (scenario === 'setup-failure') { response.writeHead(503).end('{}'); return; }
      if (scenario === 'rate-limit') { response.writeHead(429, { 'Retry-After': '60' }).end('{}'); return; }
      response.writeHead(200, { 'Content-Type': 'application/json' });
      response.write('{'); // The body never completes; cancellation must still export diagnostics.
      setTimeout(() => child.kill('SIGTERM'), 50);
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    try {
      child = spawn(process.execPath, ['tests/load/passenger-load.mjs', '--run', '--base-url', `http://127.0.0.1:${server.address().port}`, '--users', '1', '--hold-seconds', '5', '--output', report], { stdio: ['ignore', 'pipe', 'pipe'] });
      const code = await new Promise((resolve, reject) => { child.on('error', reject); child.on('exit', resolve); });
      assert.equal(code, 1);
      const result = JSON.parse(await readFile(report, 'utf8'));
      assert.ok(result.stopReason);
      assert.equal(result.reachedRequestedUsers, false);
      assert.equal(result.stages.length, 0);
      if (scenario === 'rate-limit') assert.match(result.stopReason, /429.*60/);
      if (scenario === 'setup-failure') assert.equal(result.errorSamples[0].status, 503);
    } finally {
      child?.kill('SIGKILL');
      server.closeAllConnections();
      await new Promise(resolve => server.close(resolve));
      await rm(directory, { recursive: true, force: true });
    }
  });
}
