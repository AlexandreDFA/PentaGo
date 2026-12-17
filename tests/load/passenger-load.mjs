#!/usr/bin/env node
// Read-only HTTP journeys. No accounts, purchases, supplier calls or administrative mutations.
import { writeFileSync, renameSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';

const args = process.argv.slice(2);
function option(name, fallback) {
  const index = args.indexOf(name);
  return index < 0 ? fallback : args[index + 1];
}
if (!args.includes('--run')) {
  console.log('Usage: node tests/load/passenger-load.mjs --run --base-url https://pentago.app --users 100 --hold-seconds 90 --output report.json');
  process.exit(0);
}
const base = new URL(option('--base-url', 'http://127.0.0.1:18080'));
if (!['http:', 'https:'].includes(base.protocol) || base.username || base.password) throw Error('Invalid origin');
const users = Number(option('--users', '100'));
const hold = Number(option('--hold-seconds', '90'));
if (!Number.isInteger(users) || users < 1 || users > 200 || !Number.isInteger(hold) || hold < 5 || hold > 600) throw Error('Use 1–200 users and 5–600 seconds');
const date = new Date().toLocaleDateString('en-CA', { timeZone: 'Europe/Lisbon' });
const output = option('--output', 'passenger-load-report.json');
const report = { startedAt: new Date().toISOString(), origin: base.origin, users, holdSeconds: hold,
  scope: 'Anonymous HTTP virtual users, public read-only APIs; not rendered browsers or authenticated purchases.',
  stages: [], stopReason: null };
let stage = null;
let publication;
let stop = false;
let shutdownTimer;
const lifetime = new AbortController();
const controllers = new Set();
const recent = [];
const samples = [];
function halt(reason) {
  if (stop) return;
  stop = true;
  report.stopReason = reason;
  console.log(JSON.stringify({ event: 'abort', reason }));
  lifetime.abort();
  for (const controller of controllers) controller.abort();
  shutdownTimer = setTimeout(() => {
    report.forcedShutdown = true;
    saveReport();
    process.exit(1);
  }, 5000);
  shutdownTimer.unref();
}
process.on('SIGINT', () => halt('Interrupted by operator'));
process.on('SIGTERM', () => halt('Interrupted by operator'));
function check(condition, message) { if (!condition) throw Error(message); }
function array(value, name) { check(Array.isArray(value), `Missing ${name}`); return value; }
function url(path, params = {}) {
  const target = new URL(path, base);
  target.search = new URLSearchParams(Object.entries(params).filter(([, value]) => value !== undefined)).toString();
  return target;
}
async function request(name, path, params, validate, body) {
  if (stop) return;
  const started = performance.now();
  const controller = new AbortController();
  controllers.add(controller);
  const timer = setTimeout(() => controller.abort(), 20000);
  let status = 0, error, engineMs;
  try {
    const response = await fetch(url(path, params), { signal: controller.signal,
      headers: { Accept: 'application/json', 'User-Agent': 'PentaGo-authorized-load-test/1.0', ...(body ? { 'Content-Type': 'application/json' } : {}) },
      method: body ? 'POST' : 'GET', body: body ? JSON.stringify(body) : undefined });
    status = response.status;
    const engine = /(?:^|,)\s*engine;dur=([0-9.]+)/.exec(response.headers.get('server-timing') ?? '');
    if(engine) engineMs = Number(engine[1]);
    if (status === 429) {
      halt(`HTTP 429 at ${name}; Retry-After=${response.headers.get('retry-after') ?? 'not supplied'}. No retries.`);
      throw Error('Rate limited');
    }
    if (!response.ok) {
      const detail = await response.text();
      let code;
      try { const json = JSON.parse(detail); code = json.codigo ?? json.resultado ?? json.estado; } catch {}
      throw Error(`HTTP ${status}${code ? ` ${String(code).slice(0, 80)}` : ''}`);
    }
    const data = await response.json();
    if (data.versao_dados && publication && data.versao_dados !== publication) {
      halt('Publication changed during the test; results would mix datasets');
      throw Error('Publication changed');
    }
    check(data.estado !== 'ERRO', `Business error: ${data.codigo ?? 'ERRO'}`);
    validate?.(data);
    return data;
  } catch (failure) {
    error = failure.message;
    if (samples.length < 60 && !(stop && failure.name === 'AbortError')) samples.push({ name, status, error });
    return undefined;
  } finally {
    clearTimeout(timer);
    controllers.delete(controller);
    const sample = { name, status, ms: performance.now() - started, engineMs, error, cancelled: stop && status === 0 };
    stage?.samples.push(sample);
    recent.push({ at: Date.now(), failed: !!error && !sample.cancelled });
    while (recent.length && recent[0].at < Date.now() - 10000) recent.shift();
    if (recent.length >= 50 && recent.filter((x) => x.failed).length / recent.length > 0.2) halt('More than 20% failures in the last 10 seconds (minimum 50 responses)');
  }
}
function summarize(current) {
  const complete = current.samples.filter((sample) => !sample.cancelled);
  const times = complete.map((sample) => sample.ms).sort((a, b) => a - b);
  const percentile = (q) => Math.round(times[Math.min(times.length - 1, Math.ceil(times.length * q) - 1)] ?? 0);
  const endpoints = {};
  for (const sample of complete) {
    const item = endpoints[sample.name] ??= { requests: 0, errors: 0, totalMs: 0, maxMs: 0, statuses: {}, timings: [] };
    item.statuses[sample.status] = (item.statuses[sample.status] ?? 0) + 1;
    item.timings.push(sample.ms);
    item.requests++; item.errors += sample.error ? 1 : 0; item.totalMs += sample.ms; item.maxMs = Math.max(item.maxMs, sample.ms);
  }
  for (const item of Object.values(endpoints)) {
    item.timings.sort((a,b) => a-b);
    for (const [key, q] of [['p95Ms', .95], ['p99Ms', .99]]) item[key] = Math.round(item.timings[Math.max(0, Math.ceil(item.timings.length*q)-1)] ?? 0);
    item.meanMs = Math.round(item.totalMs / item.requests); item.maxMs = Math.round(item.maxMs); delete item.totalMs; delete item.timings;
  }
  const engines = complete.filter(s => !s.error && s.name === 'journey-planning' && Number.isFinite(s.engineMs) && s.engineMs > 0).map(s => s.engineMs).sort((a,b) => a-b);
  return { engine: engines.length ? {samples: engines.length, p95Ms: engines[Math.ceil(engines.length*.95)-1]} : null, users: current.users, seconds: Math.round((Date.now() - current.started) / 1000), requests: complete.length,
    errors: complete.filter((sample) => sample.error).length, cancelled: current.samples.length - complete.length,
    p50Ms: percentile(.5), p95Ms: percentile(.95), p99Ms: percentile(.99), endpoints };
}

try {
const catalogue = await request('setup-catalogue', '/api/p2/pesquisar-rede', { limite: '40', data: date },
  (data) => array(data.dados?.resultados, 'results'));
check(catalogue?.versao_dados, 'No active dataset; no load was started');
publication = catalogue.versao_dados;
report.dataset = publication;
const lines = catalogue.dados.resultados.filter((item) => item.tipo === 'LINHA').slice(0, 16);
check(lines.length, 'No published lines');
const fixtures = [];
for (const line of lines.slice(0, 6)) {
  const variants = await request('setup-variants', '/api/p2/consultar-variantes', {
    id_linha: line.id, data: date, vista: 'percursos', limite: '50', versao_dados: publication,
  }, (data) => array(data.dados?.variantes, 'variants'));
  const trip = variants?.dados.variantes[0]?.id_viagem;
  if (!trip) continue;
  const pattern = await request('setup-pattern', '/api/p2/consultar-percurso', {
    id_linha: line.id, id_viagem: trip, versao_dados: publication,
  }, (data) => check(data.dados?.id_linha === line.id && data.dados?.id_viagem === trip && Array.isArray(data.dados?.paragens), 'Pattern/line/trip mismatch'));
  if (pattern?.dados.paragens.length) fixtures.push({ line, trip, stops: pattern.dados.paragens });
}
check(fixtures.length, 'No consistent line/trip/stop fixture; no load was started');
report.fixtures = fixtures.map(({ line, trip, stops }) => ({ line: line.id, source: line.fonte, trip, stops: stops.length }));
const pinned = { versao_dados: publication };
async function pause(ms) { try { await sleep(ms, undefined, { signal: lifetime.signal }); } catch (error) { if (error.name !== 'AbortError') throw error; } }
async function virtualUser(index, deadline) {
  await pause(Math.random() * 2000);
  const fixture = fixtures[index % fixtures.length];
  let iteration = 0;
  while (Date.now() < deadline && !stop) {
    const step = iteration++ % 7;
    if (step === 0) await request('catalogue', '/api/p2/pesquisar-rede', { limite: '40', inicio: String((index % 2) * 40), data: date, ...pinned },
      (data) => check(array(data.dados?.resultados, 'results').length <= 40, 'Pagination exceeds limit'));
    if (step === 1) await request('variants', '/api/p2/consultar-variantes', { id_linha: fixture.line.id, data: date, vista: 'percursos', limite: '50', ...pinned },
      (data) => check(array(data.dados?.variantes, 'variants').every((item) => !!item.id_viagem), 'Invalid variant'));
    if (step === 2) await request('pattern', '/api/p2/consultar-percurso', { id_linha: fixture.line.id, id_viagem: fixture.trip, ...pinned },
      (data) => check(data.dados?.id_linha === fixture.line.id && data.dados?.id_viagem === fixture.trip, 'Pattern mismatch'));
    if (step === 3) await request('timetable', '/api/p2/consultar-horarios-data', { id_linha: fixture.line.id, id_variante: fixture.trip,
      id_paragem: fixture.stops[0].id_paragem, data: date, desde_segundos: '0', limite: '20', ...pinned },
      (data) => {
        const rows = array(data.dados?.horarios, 'timetable');
        check(rows.length <= 20 && rows.every((item) => item.id_linha === fixture.line.id && item.id_paragem === fixture.stops[0].id_paragem), 'Timetable context mismatch');
        const times = rows.map((item) => Date.parse(item.partida_programada));
        check(times.every((value, i) => Number.isFinite(value) && (!i || value >= times[i - 1])), 'Unordered or invalid departure times');
      });
    if (step === 4) await request('positions-cache', '/api/p5/posicoes', {},
      (data) => check(Array.isArray(data.veiculos) || ['INDISPONIVEL', 'PARCIAL', 'SEM_DADOS', 'EXPIRADO'].includes(data.estado), 'Invalid realtime response'));
    if (step === 5) await request('stop', '/api/p2/consultar-paragem', { id_paragem: fixture.stops[0].id_paragem, ...pinned },
      (data) => check(data.dados?.id_paragem === fixture.stops[0].id_paragem && Array.isArray(data.dados?.linhas), 'Stop mismatch'));
    if (step === 6) {
      const start = fixture.stops[0], end = fixture.stops.at(-1);
      await request('journey-planning', '/api/p1/pesquisar', {}, (data) => {
        const journeys = array(data.percursos, 'journey alternatives');
        check(journeys.every((item) => item.versao_dados === publication && Array.isArray(item.etapas) && item.etapas.length > 0
          && Date.parse(item.hora_chegada) >= Date.parse(item.hora_partida)), 'Invalid journey composition');
      }, { origem: `${start.latitude},${start.longitude}`, destino: `${end.latitude},${end.longitude}`,
        data_viagem: date, hora_viagem: new Date().toLocaleTimeString('en-GB', { timeZone: 'Europe/Lisbon', hour: '2-digit', minute: '2-digit' }),
        max_transbordos: 3, max_distancia_pe: 1500 });
    }
    await pause(1000 + Math.random() * 2000);
  }
}
const plan = [...new Set([Math.min(5, users), Math.min(25, users), Math.min(50, users), Math.min(100, users), users])];
for (const count of plan) {
  if (stop) break;
  const seconds = count === users ? hold : 20;
  stage = { users: count, started: Date.now(), samples: [] };
  recent.length = 0;
  console.log(JSON.stringify({ event: 'stage-start', users: count, seconds }));
  const progress = setInterval(() => console.log(JSON.stringify({ event: 'progress', ...summarize(stage) })), 15000);
  try { await Promise.all(Array.from({ length: count }, (_, index) => virtualUser(index, Date.now() + seconds * 1000))); }
  finally { clearInterval(progress); }
  const result = summarize(stage);
  report.stages.push(result);
  stage = null;
  saveReport();
  console.log(JSON.stringify({ event: 'stage-end', ...result }));
}
} catch (error) {
  halt(error.message);
} finally {
  saveReport();
  clearTimeout(shutdownTimer);
}
function saveReport() {
  report.finishedAt = new Date().toISOString();
  report.errorSamples = samples;
  report.reachedRequestedUsers = report.stages.some((item) => item.users === users) && !stop;
  const snapshot = stage ? { ...report, activeStage: summarize(stage) } : report;
  writeFileSync(output + '.part', JSON.stringify(snapshot, null, 2) + '\n', { mode: 0o600 });
  renameSync(output + '.part', output);
}
console.log(JSON.stringify({ event: 'report', output, reachedRequestedUsers: report.reachedRequestedUsers, stopReason: report.stopReason }));
if (stop || report.stages.some((item) => item.errors)) process.exitCode = 1;
