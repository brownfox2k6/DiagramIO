/**
 * S2: Open-model (constant-arrival-rate) Heavy List, Search & Version History (QAS-PERF-02).
 * Targets GET /diagrams, GET /diagrams?title=...&diagramType=..., GET /diagrams/public,
 * and GET /diagrams/{id}/versions.
 */
import http from 'k6/http';
import { check } from 'k6';
import {
  API_PREFIX,
  buildHeaders,
  buildSummaryHandler,
  loadManifest,
  loginUser,
  recordStatus,
} from './lib/common.js';

const RATE = Number(__ENV.RATE || 20);
const DURATION = __ENV.DURATION || '30s';
const PRE_ALLOCATED_VUS = Number(__ENV.PRE_ALLOCATED_VUS || Math.max(8, Math.ceil(RATE * 0.5)));
const MAX_VUS = Number(__ENV.MAX_VUS || Math.max(32, RATE * 2));

const manifest = loadManifest();

export const options = {
  scenarios: {
    s2_list_search: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: PRE_ALLOCATED_VUS,
      maxVUs: MAX_VUS,
    },
  },
  summaryTrendStats: ['avg', 'med', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const loginCount = Math.min(manifest.users.length, 10);
  const sessions = [];
  const tokenByEmail = {};
  for (let i = 0; i < loginCount; i += 1) {
    const u = manifest.users[i];
    const s = loginUser(u.email, u.password);
    sessions.push(s);
    tokenByEmail[u.email] = s.accessToken;
  }

  const versionTargets = (manifest.versionedDiagrams || [])
    .filter((d) => tokenByEmail[d.ownerEmail] || d.viewToken)
    .map((d) => ({
      id: d.id,
      token: tokenByEmail[d.ownerEmail] || null,
      shareToken: d.viewToken || null,
    }));

  return { sessions, versionTargets };
}

export default function (data) {
  const session = data.sessions[(__VU + __ITER) % data.sessions.length];
  const roll = (__VU * 31 + __ITER * 17) % 100;

  if (roll < 35) {
    const res = http.get(`${API_PREFIX}/diagrams?page=0&size=20`, {
      headers: buildHeaders({ token: session.accessToken }),
      tags: { scenario: 'S2', endpoint: 'list_my_diagrams' },
    });
    recordStatus(res, { endpoint: 'list_my_diagrams' });
    check(res, { 'S2 list my diagrams 200': (r) => r.status === 200 });
  } else if (roll < 65) {
    const keywords = manifest.searchKeywords || ['Kiến trúc', 'Order'];
    const kw = encodeURIComponent(keywords[(__VU + __ITER) % keywords.length]);
    const dtype = __ITER % 2 === 0 ? 'UML' : 'ERD';
    const res = http.get(`${API_PREFIX}/diagrams?title=${kw}&diagramType=${dtype}&page=0&size=20`, {
      headers: buildHeaders({ token: session.accessToken }),
      tags: { scenario: 'S2', endpoint: 'search_diagrams' },
    });
    recordStatus(res, { endpoint: 'search_diagrams' });
    check(res, { 'S2 search diagrams 200': (r) => r.status === 200 });
  } else if (roll < 85) {
    const res = http.get(`${API_PREFIX}/diagrams/public?page=0&size=20`, {
      headers: buildHeaders(),
      tags: { scenario: 'S2', endpoint: 'list_public_diagrams' },
    });
    recordStatus(res, { endpoint: 'list_public_diagrams' });
    check(res, { 'S2 list public 200': (r) => r.status === 200 });
  } else if (data.versionTargets.length > 0) {
    const target = data.versionTargets[(__VU + __ITER) % data.versionTargets.length];
    const headers = target.token
      ? buildHeaders({ token: target.token })
      : buildHeaders({ shareToken: target.shareToken });
    const res = http.get(`${API_PREFIX}/diagrams/${target.id}/versions`, {
      headers,
      tags: { scenario: 'S2', endpoint: 'list_versions' },
    });
    recordStatus(res, { endpoint: 'list_versions' });
    check(res, { 'S2 list versions 200': (r) => r.status === 200 });
  }
}

export const handleSummary = buildSummaryHandler('S2_list_search_open');
