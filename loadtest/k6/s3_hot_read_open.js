/**
 * S3: Open-model (constant-arrival-rate) Read-heavy Hot Diagrams & X-Share-Token (QAS-PERF-03).
 * Repeatedly reads hot diagrams via GET /diagrams/{id} (with X-Share-Token) and GET /shares/{token}.
 * Supports SEND_ETAG=true|false (If-None-Match -> 304) and ACCEPT_GZIP=true|false.
 */
import http from 'k6/http';
import { check } from 'k6';
import {
  API_PREFIX,
  SEND_ETAG,
  buildHeaders,
  buildSummaryHandler,
  loadManifest,
  recordStatus,
} from './lib/common.js';

const RATE = Number(__ENV.RATE || 25);
const DURATION = __ENV.DURATION || '30s';
const PRE_ALLOCATED_VUS = Number(__ENV.PRE_ALLOCATED_VUS || Math.max(8, Math.ceil(RATE * 0.5)));
const MAX_VUS = Number(__ENV.MAX_VUS || Math.max(32, RATE * 2));

const manifest = loadManifest();
const hotDiagrams = (manifest.hotDiagrams || []).filter((d) => d.viewToken);
if (hotDiagrams.length === 0) {
  throw new Error('Manifest has no hotDiagrams with viewToken. Run seed_data.py first.');
}

// Per-VU ETag cache for conditional requests when SEND_ETAG=true
const etagCache = {};

export const options = {
  scenarios: {
    s3_hot_reads: {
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

function extractEtag(res) {
  return res.headers.ETag || res.headers.Etag || res.headers.etag || null;
}

export default function () {
  // Skewed hot-set access: 80% hits top 20% hot diagrams
  const topCount = Math.max(1, Math.ceil(hotDiagrams.length * 0.2));
  const useTop = ((__VU * 13 + __ITER * 7) % 100) < 80;
  const idx = useTop
    ? (__VU + __ITER) % topCount
    : (__VU + __ITER) % hotDiagrams.length;
  const diagram = hotDiagrams[idx];

  const useDirectEndpoint = (__ITER % 5) < 3; // 60% GET /diagrams/{id} + X-Share-Token, 40% GET /shares/{token}

  if (useDirectEndpoint) {
    const cacheKey = `diagram:${diagram.id}`;
    const etag = SEND_ETAG ? etagCache[cacheKey] : null;
    const res = http.get(`${API_PREFIX}/diagrams/${diagram.id}`, {
      headers: buildHeaders({ shareToken: diagram.viewToken, etag }),
      tags: { scenario: 'S3', endpoint: 'get_diagram_by_share_header' },
    });
    recordStatus(res, { endpoint: 'get_diagram_by_share_header' });
    const returnedEtag = extractEtag(res);
    if (SEND_ETAG && returnedEtag) {
      etagCache[cacheKey] = returnedEtag;
    }
    check(res, {
      'S3 get diagram 200 or 304': (r) => r.status === 200 || (SEND_ETAG && r.status === 304),
    });
  } else {
    const cacheKey = `share:${diagram.viewToken}`;
    const etag = SEND_ETAG ? etagCache[cacheKey] : null;
    const res = http.get(`${API_PREFIX}/shares/${diagram.viewToken}`, {
      headers: buildHeaders({ etag }),
      tags: { scenario: 'S3', endpoint: 'get_public_share' },
    });
    recordStatus(res, { endpoint: 'get_public_share' });
    const returnedEtag = extractEtag(res);
    if (SEND_ETAG && returnedEtag) {
      etagCache[cacheKey] = returnedEtag;
    }
    check(res, {
      'S3 get share 200 or 304': (r) => r.status === 200 || (SEND_ETAG && r.status === 304),
    });
  }
}

export const handleSummary = buildSummaryHandler('S3_hot_read_open');
