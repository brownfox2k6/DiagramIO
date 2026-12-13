import http from 'k6/http';
import { check, fail, sleep } from 'k6';
import { vu } from 'k6/execution';
import { Rate, Trend } from 'k6/metrics';
import { API_PREFIX, buildHeaders, buildRealisticPayloadObject } from './lib/common.js';

const mixed = __ENV.EXPORT_LOAD === 'true';
const duration = __ENV.DURATION || '60s';
const coreRate = Number(__ENV.CORE_RATE || 12);
const exportRate = Number(__ENV.EXPORT_BATCHES_PER_10S || 2);
const maxCoreVus = 16;
const maxExportVus = 8;
const maxP95Increase = Number(__ENV.MAX_P95_INCREASE || 0.20);
const previous = mixed ? JSON.parse(open(__ENV.BASELINE_SUMMARY)) : null;
const readTime = new Trend('core_read_ms', true);
const writeTime = new Trend('core_write_ms', true);
const coreSuccess = new Rate('core_success');
const exportSuccess = new Rate('export_success');
const corePayload = buildRealisticPayloadObject(32);
const exportPayload = buildRealisticPayloadObject(1400);

if (mixed && (!previous || previous.mode !== 'baseline' || previous.coreRate !== coreRate
    || previous.duration !== duration || previous.coreSuccessRate !== 1 || previous.dropCount !== 0
    || !previous.readP95 || !previous.writeP95 || !Number.isFinite(maxP95Increase) || maxP95Increase < 0)) {
  throw new Error('BASELINE_SUMMARY must be a successful baseline for the same core rate and duration.');
}

export const options = {
  discardResponseBodies: true,
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    core: {
      executor: 'constant-arrival-rate', exec: 'core', rate: coreRate, timeUnit: '1s',
      duration, preAllocatedVUs: maxCoreVus, maxVUs: maxCoreVus,
    },
    ...(mixed ? {
      exports: {
        executor: 'constant-arrival-rate', exec: 'exportDiagram', rate: exportRate, timeUnit: '10s',
        duration, preAllocatedVUs: 4, maxVUs: maxExportVus,
      },
    } : {}),
  },
  thresholds: {
    core_success: ['rate==1'],
    dropped_iterations: ['count==0'],
    ...(mixed ? {
      export_success: ['rate==1'],
      core_read_ms: ["p(95)<=" + (previous.readP95 * (1 + maxP95Increase))],
      core_write_ms: ["p(95)<=" + (previous.writeP95 * (1 + maxP95Increase))],
    } : {}),
  },
};

const json = { responseType: 'text' };

function parameters(token, operation, extra = {}) {
  return {
    headers: buildHeaders({ token, contentType: 'application/json' }),
    tags: { name: operation },
    ...extra,
  };
}

function createFixture(token, title, payload) {
  const created = http.post(API_PREFIX + '/diagrams',
    JSON.stringify({ title, diagramType: 'UML' }), parameters(token, 'fixture_create', json));
  if (created.status !== 201) {
    fail('Creating fixture failed with HTTP ' + created.status);
  }
  const id = created.json('id');
  const response = update(token, id, title, created.json('version'), payload);
  if (response.status !== 200) {
    fail('Writing fixture failed with HTTP ' + response.status);
  }
  return id;
}

function update(token, id, title, version, payload) {
  return http.put(API_PREFIX + '/diagrams/' + id, JSON.stringify({
    title, diagramType: 'UML', version, data: payload, isPublic: false,
  }), parameters(token, 'diagram_update'));
}

export function setup() {
  const username = 'export-load-' + Date.now();
  const email = username + '@example.test';
  const password = 'ExportLoad!26';
  const registered = http.post(API_PREFIX + '/auth/register',
    JSON.stringify({ username, email, password }),
    parameters(null, 'setup_register'));
  if (registered.status !== 201) {
    fail('Fixture account registration failed with HTTP ' + registered.status);
  }
  const login = http.post(API_PREFIX + '/auth/login', JSON.stringify({ email, password }),
    parameters(null, 'setup_login', json));
  if (login.status !== 200) {
    fail('Fixture login failed with HTTP ' + login.status);
  }
  const token = login.json('accessToken');
  const coreIds = [];
  for (let index = 0; index < maxCoreVus + maxExportVus; index += 1) {
    coreIds.push(createFixture(token, 'Control diagram', corePayload));
  }
  const exportId = mixed ? createFixture(token, 'Large export fixture', exportPayload) : null;
  return { token, coreIds, exportId };
}

export function core(data) {
  const id = data.coreIds[(vu.idInTest - 1) % data.coreIds.length];
  const read = http.get(API_PREFIX + '/diagrams/' + id, parameters(data.token, 'diagram_read', json));
  readTime.add(read.timings.duration);
  if (read.status !== 200) {
    coreSuccess.add(false);
    return;
  }
  const write = update(data.token, id, 'Control diagram', read.json('version'), corePayload);
  writeTime.add(write.timings.duration);
  coreSuccess.add(write.status === 200);
}

export function exportDiagram(data) {
  const endpoint = API_PREFIX + '/diagrams/' + data.exportId + '/exports';
  const accepted = http.batch(['JSON', 'SVG', 'PNG'].map((format) => ({
    method: 'POST', url: endpoint, body: JSON.stringify({ format }),
    params: parameters(data.token, 'export_create', json),
  })));
  const base = API_PREFIX.slice(0, -'/api/v1'.length);
  let pending = [];
  for (const response of accepted) {
    if (check(response, { 'export accepted': (result) => result.status === 202 })) {
      pending.push(base + response.json('statusUrl'));
    } else {
      exportSuccess.add(false);
    }
  }
  for (let attempt = 0; attempt < 80 && pending.length > 0; attempt += 1) {
    const statuses = http.batch(pending.map((url) => ({
      method: 'GET', url, params: parameters(data.token, 'export_status', json),
    })));
    pending = pending.filter((url, index) => {
      const response = statuses[index];
      if (response.status !== 200 || response.json('status') === 'FAILED') {
        exportSuccess.add(false);
        return false;
      }
      if (response.json('status') === 'COMPLETED') {
        const download = http.get(base + response.json('downloadUrl'), parameters(data.token, 'export_download'));
        exportSuccess.add(download.status === 200);
        return false;
      }
      return true;
    });
    if (pending.length > 0) {
      sleep(0.25);
    }
  }
  pending.forEach(() => exportSuccess.add(false));
}

export function teardown(data) {
  for (const id of [...data.coreIds, ...(data.exportId ? [data.exportId] : [])]) {
    http.del(API_PREFIX + '/diagrams/' + id, null, parameters(data.token, 'fixture_delete'));
  }
}

export function handleSummary(data) {
  const metrics = data.metrics;
  const summary = {
    mode: mixed ? 'mixed' : 'baseline',
    duration,
    coreRate,
    exportBatchesPer10Seconds: mixed ? exportRate : 0,
    readP95: metrics.core_read_ms?.values['p(95)'],
    writeP95: metrics.core_write_ms?.values['p(95)'],
    dropCount: metrics.dropped_iterations?.values.count || 0,
    coreSuccessRate: metrics.core_success?.values.rate,
    exportSuccessRate: metrics.export_success?.values.rate,
    exportsAttempted: mixed
      ? metrics.export_success?.values.passes + metrics.export_success?.values.fails
      : 0,
  };
  if (mixed) {
    summary.readP95ChangePercent = (summary.readP95 / previous.readP95 - 1) * 100;
    summary.writeP95ChangePercent = (summary.writeP95 / previous.writeP95 - 1) * 100;
  }
  const report = JSON.stringify(summary, null, 2) + '\n';
  return __ENV.SUMMARY_PATH ? { stdout: report, [__ENV.SUMMARY_PATH]: report } : { stdout: report };
}
