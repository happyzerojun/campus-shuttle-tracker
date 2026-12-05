// 조선대 셔틀 부하 테스트 (k6)
//
//   기사: 버스 BUSES대가 SEND_INTERVAL_S초마다 위치 1건을 HTTP로 보낸다.
//   학생: STUDENTS명이 화면을 열고(노선·현재 위치 조회) 웹소켓(STOMP)으로 /topic/buses 를 구독한 채 기다린다.
//
// 실행은 ./run.sh 를 쓴다(서버 CPU 사용량도 함께 잰다). 끝난 뒤 ./cleanup.sh 로 시험용 차량·운행·이력을 지운다.

import http from 'k6/http';
import ws from 'k6/ws';
import exec from 'k6/execution';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE_URL = (__ENV.BASE_URL || 'http://localhost:23133').replace(/\/$/, '');
const WS_URL = BASE_URL.replace(/^http/, 'ws') + '/ws';
const ADMIN_PIN = __ENV.ADMIN_PIN;
const BUSES = parseInt(__ENV.BUSES || '20', 10);
const SEND_INTERVAL_S = parseFloat(__ENV.SEND_INTERVAL_S || '5');
const STUDENTS = parseInt(__ENV.STUDENTS || '300', 10);
const DURATION_S = parseInt(__ENV.DURATION_S || '60', 10);
// 학생들이 한꺼번에 접속하지 않도록 이 시간에 걸쳐 나눠 들어온다.
const RAMP_S = parseInt(__ENV.RAMP_S || '15', 10);
const RUN_NAME = __ENV.RUN_NAME || 'run';
const BUS_PREFIX = '부하테스트-';
const DRIVER_PIN = '4826';

const locationPostMs = new Trend('location_post_ms', true);
const locationErrors = new Rate('location_errors');
const locationPosts = new Counter('location_posts');
const pageLoadMs = new Trend('student_page_load_ms', true);
const pageLoadErrors = new Rate('student_page_load_errors');
// 서버가 위치를 받은 시각(receivedAtMs)부터 학생 소켓에 도착할 때까지. 부하 생성기와 서버가 같은 머신이라 시계가 같다.
const wsDeliveryMs = new Trend('ws_delivery_ms', true);
const wsFrames = new Counter('ws_frames');
const wsBusUpdates = new Counter('ws_bus_updates');
const wsConnectErrors = new Rate('ws_connect_errors');
const wsDropped = new Counter('ws_dropped_connections');

const scenarios = {};
if (BUSES > 0) {
  scenarios.drivers = { executor: 'constant-vus', exec: 'driver', vus: BUSES, duration: `${DURATION_S}s`, gracefulStop: '10s' };
}
if (STUDENTS > 0) {
  scenarios.students = {
    executor: 'per-vu-iterations', exec: 'student', vus: STUDENTS, iterations: 1, maxDuration: `${DURATION_S + 10}s`,
  };
}

export const options = {
  scenarios,
  setupTimeout: '300s',
  teardownTimeout: '300s',
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

const JSON_HEADERS = { 'Content-Type': 'application/json' };

function bearer(token) {
  return { headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` } };
}

function mustBe200(res, what) {
  if (res.status !== 200) {
    exec.test.abort(`${what} 실패: HTTP ${res.status} ${res.body}`);
  }
  return res;
}

/** 시험용 차량을 등록하고, 차량마다 기사 로그인 후 운행을 시작해 둔다. */
export function setup() {
  if (!ADMIN_PIN) {
    exec.test.abort('ADMIN_PIN 환경 변수가 필요합니다');
  }
  const routes = mustBe200(http.get(`${BASE_URL}/v1/routes`), '노선 조회').json();
  const route = routes.find((r) => r.lengthM !== null && (!__ENV.ROUTE_ID || String(r.id) === __ENV.ROUTE_ID));
  if (!route) {
    exec.test.abort('운행할 수 있는 노선이 없습니다');
  }
  const admin = mustBe200(
    http.post(`${BASE_URL}/v1/admin/login`, JSON.stringify({ pin: ADMIN_PIN }), { headers: JSON_HEADERS }),
    '관리자 로그인',
  ).json('token');

  const runId = Date.now().toString(36);
  const buses = [];
  for (let i = 0; i < BUSES; i++) {
    const name = `${BUS_PREFIX}${runId}-${String(i + 1).padStart(3, '0')}`;
    const id = mustBe200(
      http.post(`${BASE_URL}/v1/admin/buses`, JSON.stringify({ name, pin: DRIVER_PIN }), bearer(admin)),
      '차량 등록',
    ).json('id');
    const token = mustBe200(
      http.post(`${BASE_URL}/v1/driver/login`, JSON.stringify({ busId: id, pin: DRIVER_PIN }), { headers: JSON_HEADERS }),
      '기사 로그인',
    ).json('token');
    mustBe200(http.post(`${BASE_URL}/v1/driver/trips`, JSON.stringify({ routeId: route.id }), bearer(token)), '운행 시작');
    buses.push({ id, name, token });
  }
  return { admin, buses, path: route.path, startedAtMs: Date.now() };
}

/** 운행을 끝내고 차량을 사용 중지한다. 운행 기록이 있는 차량은 API로 지울 수 없어 행 삭제는 cleanup.sh 가 한다. */
export function teardown(data) {
  for (const bus of data.buses) {
    http.post(`${BASE_URL}/v1/driver/trips/current/end`, null, bearer(bus.token));
    http.put(`${BASE_URL}/v1/admin/buses/${bus.id}`, JSON.stringify({ name: bus.name, active: false }), bearer(data.admin));
  }
}

let busIndex = -1;
let step = 0;

export function driver(data) {
  if (busIndex < 0) {
    // VU마다 버스 한 대를 맡는다. 실제 버스들은 서로 다른 순간에 보내므로 첫 전송 시점을 흩어 놓는다.
    busIndex = exec.scenario.iterationInTest % data.buses.length;
    step = Math.floor((busIndex * data.path.length) / data.buses.length);
    sleep(Math.random() * SEND_INTERVAL_S);
  }
  const bus = data.buses[busIndex];
  const point = data.path[step++ % data.path.length];
  const body = JSON.stringify({
    points: [{ lat: point[0], lng: point[1], speedMps: 6.5, accuracyM: 8, recordedAtMs: Date.now() }],
  });
  const started = Date.now();
  const res = http.post(`${BASE_URL}/v1/driver/locations`, body, {
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${bus.token}` },
    tags: { name: 'POST /v1/driver/locations' },
  });
  const ok = check(res, { '위치 전송 200·수락 1건': (r) => r.status === 200 && r.json('accepted') === 1 });
  locationPosts.add(1);
  locationErrors.add(!ok);
  locationPostMs.add(res.timings.duration);
  sleep(Math.max(0, SEND_INTERVAL_S - (Date.now() - started) / 1000));
}

export function student(data) {
  const endAtMs = data.startedAtMs + DURATION_S * 1000;
  sleep(Math.random() * RAMP_S);

  // 화면을 처음 열 때 하는 조회 두 건
  for (const path of ['/v1/routes', '/v1/live']) {
    const res = http.get(`${BASE_URL}${path}`, { tags: { name: `GET ${path}` } });
    pageLoadMs.add(res.timings.duration);
    pageLoadErrors.add(res.status !== 200);
  }

  let closedByTest = false;
  const res = ws.connect(WS_URL, {}, (socket) => {
    socket.on('open', () => {
      socket.send('CONNECT\naccept-version:1.2\nheart-beat:0,0\n\n\0');
    });
    socket.on('message', (frame) => {
      if (frame.startsWith('CONNECTED')) {
        socket.send('SUBSCRIBE\nid:sub-0\ndestination:/topic/buses\n\n\0');
        return;
      }
      if (!frame.startsWith('MESSAGE')) {
        return;
      }
      const now = Date.now();
      wsFrames.add(1);
      const event = JSON.parse(frame.substring(frame.indexOf('\n\n') + 2, frame.lastIndexOf('\0')));
      // 버스 1대짜리 메시지(bus)와 여러 대를 묶은 메시지(buses)를 모두 센다.
      const buses = event.buses || (event.bus ? [event.bus] : []);
      for (const bus of buses) {
        if (bus.receivedAtMs) {
          wsBusUpdates.add(1);
          wsDeliveryMs.add(now - bus.receivedAtMs);
        }
      }
    });
    socket.setTimeout(() => {
      closedByTest = true;
      socket.close();
    }, Math.max(1000, endAtMs - Date.now()));
  });
  const connected = check(res, { '웹소켓 연결(101)': (r) => r && r.status === 101 });
  wsConnectErrors.add(!connected);
  if (connected && !closedByTest) {
    wsDropped.add(1);
  }
}

function metric(data, name, field) {
  const m = data.metrics[name];
  return m && m.values[field] !== undefined ? m.values[field] : null;
}

function round(value, digits) {
  return value === null ? null : Number(value.toFixed(digits));
}

export function handleSummary(data) {
  // 차량 등록·정리 시간을 뺀, 시나리오가 실제로 돈 시간으로 처리량을 계산한다.
  const seconds = DURATION_S;
  const posts = metric(data, 'location_posts', 'count') || 0;
  const frames = metric(data, 'ws_frames', 'count') || 0;
  const updates = metric(data, 'ws_bus_updates', 'count') || 0;
  const result = {
    name: RUN_NAME,
    config: { buses: BUSES, sendIntervalS: SEND_INTERVAL_S, students: STUDENTS, durationS: DURATION_S, rampS: RAMP_S },
    locationPost: {
      count: posts,
      perSecond: round(posts / seconds, 1),
      errorRatePct: round((metric(data, 'location_errors', 'rate') || 0) * 100, 3),
      medMs: round(metric(data, 'location_post_ms', 'med'), 1),
      p95Ms: round(metric(data, 'location_post_ms', 'p(95)'), 1),
      p99Ms: round(metric(data, 'location_post_ms', 'p(99)'), 1),
      maxMs: round(metric(data, 'location_post_ms', 'max'), 1),
    },
    studentPageLoad: {
      p95Ms: round(metric(data, 'student_page_load_ms', 'p(95)'), 1),
      errorRatePct: round((metric(data, 'student_page_load_errors', 'rate') || 0) * 100, 3),
    },
    webSocket: {
      connectErrorRatePct: round((metric(data, 'ws_connect_errors', 'rate') || 0) * 100, 3),
      droppedConnections: metric(data, 'ws_dropped_connections', 'count') || 0,
      framesPerSecond: round(frames / seconds, 0),
      busUpdatesPerSecond: round(updates / seconds, 0),
      deliveryMedMs: round(metric(data, 'ws_delivery_ms', 'med'), 1),
      deliveryP95Ms: round(metric(data, 'ws_delivery_ms', 'p(95)'), 1),
      deliveryP99Ms: round(metric(data, 'ws_delivery_ms', 'p(99)'), 1),
      deliveryMaxMs: round(metric(data, 'ws_delivery_ms', 'max'), 1),
    },
    httpFailedRatePct: round((metric(data, 'http_req_failed', 'rate') || 0) * 100, 3),
  };
  const text = JSON.stringify(result, null, 2);
  return { stdout: `${text}\n`, [`results/${RUN_NAME}.json`]: `${text}\n` };
}
