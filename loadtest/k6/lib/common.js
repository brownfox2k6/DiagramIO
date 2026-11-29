import http from 'k6/http';
import { Counter } from 'k6/metrics';

export const BASE_URL = (__ENV.BASE_URL || 'http://localhost:8080').replace(/\/+$/, '');
export const API_PREFIX = `${BASE_URL}/api/v1`;
export const MANIFEST_PATH = __ENV.MANIFEST_PATH || '../seed/seed-manifest.json';
export const SUMMARY_PATH = __ENV.SUMMARY_PATH || '';
export const SEND_ETAG = String(__ENV.SEND_ETAG || 'false').toLowerCase() === 'true';
export const ACCEPT_GZIP = String(__ENV.ACCEPT_GZIP || 'false').toLowerCase() === 'true';

export const status2xx = new Counter('http_status_2xx');
export const status304 = new Counter('http_status_304');
export const status409 = new Counter('http_status_409');
export const status413 = new Counter('http_status_413');
export const status429 = new Counter('http_status_429');
export const status503 = new Counter('http_status_503');
export const status500 = new Counter('http_status_500');
export const statusOther = new Counter('http_status_other');

export function loadManifest() {
  const raw = open(MANIFEST_PATH);
  return JSON.parse(raw);
}

export function recordStatus(res, tags = {}) {
  const code = res.status;
  if (code >= 200 && code < 300) {
    status2xx.add(1, tags);
  } else if (code === 304) {
    status304.add(1, tags);
  } else if (code === 409) {
    status409.add(1, tags);
  } else if (code === 413) {
    status413.add(1, tags);
  } else if (code === 429) {
    status429.add(1, tags);
  } else if (code === 503) {
    status503.add(1, tags);
  } else if (code >= 500) {
    status500.add(1, tags);
  } else {
    statusOther.add(1, tags);
  }
}

export function buildHeaders({ token, shareToken, etag, contentType, acceptGzip = ACCEPT_GZIP } = {}) {
  const headers = {
    Accept: 'application/json',
    'Accept-Encoding': acceptGzip ? 'gzip' : 'identity',
  };
  if (contentType) {
    headers['Content-Type'] = contentType;
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  if (shareToken) {
    headers['X-Share-Token'] = shareToken;
  }
  if (etag) {
    headers['If-None-Match'] = etag;
  }
  return headers;
}

export function loginUser(email, password) {
  const res = http.post(
    `${API_PREFIX}/auth/login`,
    JSON.stringify({ email, password }),
    { headers: buildHeaders({ contentType: 'application/json', acceptGzip: false }), tags: { endpoint: 'setup_login' } }
  );
  if (res.status !== 200) {
    throw new Error(`Setup login failed for ${email}: status=${res.status} body=${res.body}`);
  }
  const body = res.json();
  return {
    email,
    accessToken: body.accessToken,
    refreshToken: body.refreshToken,
  };
}

/**
 * Pre-builds a realistic UML/ERD DiagramData JSON object with target size in KB
 * (typically 100 KB - 1024 KB) at init time so VUs spend minimal CPU during the run.
 */
export function buildRealisticPayloadObject(targetKb, diagramType = 'UML') {
  const targetBytes = Math.min(targetKb * 1024, 1900 * 1024);
  const nodes = [];
  const edges = [];
  let estimated = 32;
  let i = 1;

  while (estimated < targetBytes) {
    const node =
      diagramType === 'UML'
        ? {
            id: `n-${i}`,
            type: 'umlClass',
            position: { x: (i % 16) * 240, y: Math.floor(i / 16) * 200 },
            data: {
              name: `DomainService${i}`,
              stereotype: '<<service>>',
              attributes: [
                { visibility: '-', name: 'id', type: 'UUID' },
                { visibility: '-', name: 'version', type: 'int' },
                { visibility: '-', name: 'updatedAt', type: 'Instant' },
              ],
              methods: [
                { visibility: '+', name: `handleCommand${i % 5}`, params: ['Request req'], returns: 'Response' },
                { visibility: '+', name: 'verifyInvariants', params: ['State s'], returns: 'boolean' },
              ],
              note: `Thành phần UML tải thực tế #${i} phục vụ kiểm thử Phase 2.`,
            },
          }
        : {
            id: `t-${i}`,
            type: 'erdTable',
            position: { x: (i % 16) * 260, y: Math.floor(i / 16) * 210 },
            data: {
              tableName: `tbl_entity_${i}`,
              columns: [
                { name: 'id', type: 'UUID', pk: true },
                { name: 'owner_id', type: 'UUID', nullable: false },
                { name: 'title', type: 'VARCHAR(255)', nullable: false },
                { name: 'updated_at', type: 'TIMESTAMPTZ', nullable: false },
              ],
              comment: `Bảng ERD tải thực tế #${i} phục vụ kiểm thử Phase 2.`,
            },
          };

    const nodeLen = JSON.stringify(node).length + 1;
    if (estimated + nodeLen > targetBytes && nodes.length > 0) {
      break;
    }
    nodes.push(node);
    estimated += nodeLen;

    if (i > 1) {
      const edge = {
        id: `e-${i - 1}`,
        source: nodes[i - 2].id,
        target: node.id,
        label: diagramType === 'UML' ? 'depends_on' : '1:N',
      };
      const edgeLen = JSON.stringify(edge).length + 1;
      if (estimated + edgeLen <= targetBytes) {
        edges.push(edge);
        estimated += edgeLen;
      }
    }
    i += 1;
  }

  return { nodes, edges };
}

export function buildSummaryHandler(scenarioName) {
  return function handleSummary(data) {
    const httpDur = data.metrics.http_req_duration ? data.metrics.http_req_duration.values : {};
    const httpReqs = data.metrics.http_reqs ? data.metrics.http_reqs.values : {};
    const getCount = (name) => (data.metrics[name] && data.metrics[name].values ? data.metrics[name].values.count : 0);

    const summary = {
      scenario: scenarioName,
      baseUrl: BASE_URL,
      config: {
        sendEtag: SEND_ETAG,
        acceptGzip: ACCEPT_GZIP,
        rate: __ENV.RATE || null,
        vus: __ENV.VUS || null,
        duration: __ENV.DURATION || null,
      },
      throughput: {
        totalRequests: httpReqs.count || 0,
        rps: Number((httpReqs.rate || 0).toFixed(2)),
      },
      latencyMs: {
        avg: Number((httpDur.avg || 0).toFixed(2)),
        p50: Number((httpDur['p(50)'] || httpDur.med || 0).toFixed(2)),
        p95: Number((httpDur['p(95)'] || 0).toFixed(2)),
        p99: Number((httpDur['p(99)'] || 0).toFixed(2)),
        max: Number((httpDur.max || 0).toFixed(2)),
      },
      statusCodes: {
        '2xx': getCount('http_status_2xx'),
        '304': getCount('http_status_304'),
        '409': getCount('http_status_409'),
        '413': getCount('http_status_413'),
        '429': getCount('http_status_429'),
        '503': getCount('http_status_503'),
        '500': getCount('http_status_500'),
        other: getCount('http_status_other'),
      },
      droppedIterations: data.metrics.dropped_iterations ? data.metrics.dropped_iterations.values.count : 0,
    };

    const outputs = {
      stdout: `\n=== ${scenarioName} Summary ===\n${JSON.stringify(summary, null, 2)}\n`,
    };
    if (SUMMARY_PATH) {
      outputs[SUMMARY_PATH] = JSON.stringify(summary, null, 2);
    }
    return outputs;
  };
}
