/**
 * S1: Closed-model Phase 1 regression workload with realistic 100 KB - 1 MB JSONB payloads (QAS-PERF-01).
 * 5-step loop: Create -> PUT (100 KB - 1 MB) -> POST /versions -> POST /restore -> Create & Open Share.
 */
import http from 'k6/http';
import { check } from 'k6';
import {
  API_PREFIX,
  buildHeaders,
  buildRealisticPayloadObject,
  buildSummaryHandler,
  loadManifest,
  loginUser,
  recordStatus,
} from './lib/common.js';

const VUS = Number(__ENV.VUS || 4);
const DURATION = __ENV.DURATION || '30s';
const CLEANUP = String(__ENV.CLEANUP || 'true').toLowerCase() === 'true';

const manifest = loadManifest();

// Pre-build realistic payloads (150 KB, 450 KB, 900 KB) in init stage to keep k6 CPU low
const PAYLOAD_POOL = [
  buildRealisticPayloadObject(150, 'UML'),
  buildRealisticPayloadObject(450, 'ERD'),
  buildRealisticPayloadObject(900, 'UML'),
];

export const options = {
  scenarios: {
    s1_closed_regression: {
      executor: 'constant-vus',
      vus: VUS,
      duration: DURATION,
    },
  },
  summaryTrendStats: ['avg', 'med', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const loginCount = Math.min(manifest.users.length, Math.max(VUS, 4));
  const sessions = [];
  for (let i = 0; i < loginCount; i += 1) {
    const u = manifest.users[i];
    sessions.push(loginUser(u.email, u.password));
  }
  return { sessions };
}

export default function (data) {
  const session = data.sessions[(__VU - 1) % data.sessions.length];
  const authJsonHeaders = buildHeaders({ token: session.accessToken, contentType: 'application/json' });
  const payloadIdx = (__VU + __ITER) % PAYLOAD_POOL.length;
  const diagramType = payloadIdx === 1 ? 'ERD' : 'UML';
  const title = `S1 Regression ${diagramType} VU${__VU}-IT${__ITER}`;

  // Step 1: POST /api/v1/diagrams
  const createRes = http.post(
    `${API_PREFIX}/diagrams`,
    JSON.stringify({ title, diagramType }),
    { headers: authJsonHeaders, tags: { scenario: 'S1', step: 'create_diagram' } }
  );
  recordStatus(createRes, { step: 'create_diagram' });
  if (!check(createRes, { 'S1 create 201': (r) => r.status === 201 })) {
    return;
  }
  const created = createRes.json();
  const diagramId = created.id;

  // Step 2: PUT /api/v1/diagrams/{id} with realistic 150 KB - 900 KB JSONB payload
  const updateRes = http.put(
    `${API_PREFIX}/diagrams/${diagramId}`,
    JSON.stringify({
      title: `${title} Updated`,
      diagramType,
      version: created.version,
      isPublic: false,
      data: PAYLOAD_POOL[payloadIdx],
    }),
    { headers: authJsonHeaders, tags: { scenario: 'S1', step: 'put_diagram' } }
  );
  recordStatus(updateRes, { step: 'put_diagram' });
  if (!check(updateRes, { 'S1 put 200': (r) => r.status === 200 })) {
    return;
  }

  // Step 3: POST /api/v1/diagrams/{id}/versions
  const versionRes = http.post(
    `${API_PREFIX}/diagrams/${diagramId}/versions`,
    JSON.stringify({ note: `S1 snapshot iter ${__ITER}` }),
    { headers: authJsonHeaders, tags: { scenario: 'S1', step: 'create_version' } }
  );
  recordStatus(versionRes, { step: 'create_version' });
  if (!check(versionRes, { 'S1 create version 201': (r) => r.status === 201 })) {
    return;
  }
  const versionId = versionRes.json().id;

  // Step 4: POST /api/v1/diagrams/{id}/versions/{version_id}/restore
  const restoreRes = http.post(
    `${API_PREFIX}/diagrams/${diagramId}/versions/${versionId}/restore`,
    null,
    { headers: buildHeaders({ token: session.accessToken }), tags: { scenario: 'S1', step: 'restore_version' } }
  );
  recordStatus(restoreRes, { step: 'restore_version' });
  check(restoreRes, { 'S1 restore 200': (r) => r.status === 200 });

  // Step 5a: POST /api/v1/diagrams/{id}/shares
  const shareRes = http.post(
    `${API_PREFIX}/diagrams/${diagramId}/shares`,
    JSON.stringify({ role: 'view' }),
    { headers: authJsonHeaders, tags: { scenario: 'S1', step: 'create_share' } }
  );
  recordStatus(shareRes, { step: 'create_share' });
  if (check(shareRes, { 'S1 create share 201': (r) => r.status === 201 })) {
    const token = shareRes.json().shareToken;
    // Step 5b: GET /api/v1/shares/{token}
    const openShareRes = http.get(`${API_PREFIX}/shares/${token}`, {
      headers: buildHeaders(),
      tags: { scenario: 'S1', step: 'open_share' },
    });
    recordStatus(openShareRes, { step: 'open_share' });
    check(openShareRes, { 'S1 open share 200': (r) => r.status === 200 });
  }

  if (CLEANUP) {
    const delRes = http.del(`${API_PREFIX}/diagrams/${diagramId}`, null, {
      headers: buildHeaders({ token: session.accessToken }),
      tags: { scenario: 'S1', step: 'cleanup_delete' },
    });
    recordStatus(delRes, { step: 'cleanup_delete' });
  }
}

export const handleSummary = buildSummaryHandler('S1_regression_closed');
