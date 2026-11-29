/**
 * S4: Open-model Mixed Workload + Auth Flood (QAS-SEC-01).
 * Runs two parallel constant-arrival-rate executors:
 *   1) legit_diagram_traffic: legitimate authenticated diagram read/list requests
 *   2) auth_flood: concurrent flood against /auth/login, /auth/register, /auth/refresh-token
 */
import http from 'k6/http';
import { check } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import {
  API_PREFIX,
  buildHeaders,
  buildSummaryHandler,
  loadManifest,
  loginUser,
  recordStatus,
} from './lib/common.js';

const DURATION = __ENV.DURATION || '30s';
const LEGIT_RATE = Number(__ENV.LEGIT_RATE || __ENV.RATE || 12);
const FLOOD_RATE = Number(__ENV.FLOOD_RATE || Math.max(10, Math.round(LEGIT_RATE * 1.5)));

const manifest = loadManifest();

const legitDuration = new Trend('legit_http_duration', true);
const floodDuration = new Trend('flood_http_duration', true);
const legitErrors = new Counter('legit_http_5xx');

export const options = {
  scenarios: {
    legit_diagram_traffic: {
      executor: 'constant-arrival-rate',
      exec: 'legitTraffic',
      rate: LEGIT_RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: Math.max(6, Math.ceil(LEGIT_RATE * 0.5)),
      maxVUs: Math.max(24, LEGIT_RATE * 2),
    },
    auth_flood: {
      executor: 'constant-arrival-rate',
      exec: 'authFlood',
      rate: FLOOD_RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: Math.max(8, Math.ceil(FLOOD_RATE * 0.5)),
      maxVUs: Math.max(32, FLOOD_RATE * 2),
    },
  },
  summaryTrendStats: ['avg', 'med', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const loginCount = Math.min(manifest.users.length, 6);
  const sessions = [];
  for (let i = 0; i < loginCount; i += 1) {
    const u = manifest.users[i];
    sessions.push(loginUser(u.email, u.password));
  }
  return {
    sessions,
    hotDiagrams: manifest.hotDiagrams || [],
    runId: Date.now(),
  };
}

export function legitTraffic(data) {
  const session = data.sessions[(__VU + __ITER) % data.sessions.length];
  const roll = (__VU + __ITER) % 3;
  let res;

  if (roll === 0) {
    res = http.get(`${API_PREFIX}/diagrams?page=0&size=20`, {
      headers: buildHeaders({ token: session.accessToken }),
      tags: { scenario: 'S4', traffic_group: 'legit', endpoint: 'list_my_diagrams' },
    });
  } else if (roll === 1 && data.hotDiagrams.length > 0) {
    const d = data.hotDiagrams[(__VU + __ITER) % data.hotDiagrams.length];
    res = http.get(`${API_PREFIX}/diagrams/${d.id}`, {
      headers: buildHeaders({ shareToken: d.viewToken }),
      tags: { scenario: 'S4', traffic_group: 'legit', endpoint: 'get_hot_diagram' },
    });
  } else {
    res = http.get(`${API_PREFIX}/diagrams/public?page=0&size=20`, {
      headers: buildHeaders(),
      tags: { scenario: 'S4', traffic_group: 'legit', endpoint: 'list_public_diagrams' },
    });
  }

  legitDuration.add(res.timings.duration);
  recordStatus(res, { traffic_group: 'legit' });
  if (res.status >= 500) {
    legitErrors.add(1);
  }
  check(res, { 'S4 legit 200': (r) => r.status === 200 });
}

export function authFlood(data) {
  const mode = (__VU + __ITER) % 3;
  const jsonHeaders = buildHeaders({ contentType: 'application/json', acceptGzip: false });
  let res;

  if (mode === 0) {
    // Login flood (triggers BCrypt verification)
    const u = manifest.users[(__VU + __ITER) % manifest.users.length];
    res = http.post(
      `${API_PREFIX}/auth/login`,
      JSON.stringify({ email: u.email, password: `WrongPass_${__ITER}` }),
      { headers: jsonHeaders, tags: { scenario: 'S4', traffic_group: 'auth_flood', endpoint: 'auth_login' } }
    );
  } else if (mode === 1) {
    // Register flood (triggers BCrypt hashing on new accounts)
    const suffix = `${data.runId}_${__VU}_${__ITER}`;
    res = http.post(
      `${API_PREFIX}/auth/register`,
      JSON.stringify({
        username: `fl_${suffix}`.slice(0, 48),
        email: `fl_${suffix}@flood.local`,
        password: 'FloodPassword!123',
      }),
      { headers: jsonHeaders, tags: { scenario: 'S4', traffic_group: 'auth_flood', endpoint: 'auth_register' } }
    );
  } else {
    // Refresh-token flood
    res = http.post(
      `${API_PREFIX}/auth/refresh-token`,
      JSON.stringify({ refreshToken: `invalid-refresh-token-${__VU}-${__ITER}` }),
      { headers: jsonHeaders, tags: { scenario: 'S4', traffic_group: 'auth_flood', endpoint: 'auth_refresh' } }
    );
  }

  floodDuration.add(res.timings.duration);
  recordStatus(res, { traffic_group: 'auth_flood' });
  check(res, {
    'S4 auth flood no 500': (r) => r.status !== 500,
  });
}

export const handleSummary = buildSummaryHandler('S4_mixed_auth_flood_open');
