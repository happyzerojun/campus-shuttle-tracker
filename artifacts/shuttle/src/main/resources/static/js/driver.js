/* 기사 화면: PIN 로그인 → 운행 시작 → 5초마다 위치 전송 → 운행 종료 */
(() => {
  'use strict';
  const { api, h, replaceChildren, notice, store, formatAgo, formatDuration } = App;

  const TOKEN_KEY = 'shuttle.driver.token';
  const QUEUE_KEY = 'shuttle.driver.queue';
  const MAX_QUEUE = 600;          // 5초 간격 기준 약 50분치. 넘으면 오래된 것부터 버린다.
  const BATCH_SIZE = 100;
  const FIX_STALE_MS = 10000;     // 마지막 측정이 이보다 오래되면 새 측정을 요청한다.

  const views = {
    login: document.getElementById('view-login'),
    idle: document.getElementById('view-idle'),
    running: document.getElementById('view-running'),
  };
  const el = {
    loginForm: document.getElementById('login-form'),
    loginBus: document.getElementById('login-bus'),
    loginPin: document.getElementById('login-pin'),
    idleBus: document.getElementById('idle-bus'),
    startForm: document.getElementById('start-form'),
    startRoute: document.getElementById('start-route'),
    logout: document.getElementById('logout-btn'),
    runBus: document.getElementById('run-bus'),
    runRoute: document.getElementById('run-route'),
    gps: document.getElementById('st-gps'),
    sent: document.getElementById('st-sent'),
    queue: document.getElementById('st-queue'),
    elapsed: document.getElementById('st-elapsed'),
    end: document.getElementById('end-btn'),
  };

  const state = {
    token: store.get(TOKEN_KEY),
    trip: null,
    sendIntervalMs: 5000,
    clockOffsetMs: 0,        // 서버 시계 - 이 기기 시계. 기기 시계가 틀려도 측정 시각을 서버 기준으로 보낸다.
    queue: loadQueue(),
    latestFix: null,
    lastQueuedFixTime: null,
    lastSentAtMs: null,
    sending: false,
    watchId: null,
    sendTimer: null,
    uiTimer: null,
    wakeLock: null,
    gpsError: null,
  };

  function loadQueue() {
    try {
      const parsed = JSON.parse(store.get(QUEUE_KEY) || '[]');
      return Array.isArray(parsed) ? parsed : [];
    } catch (ignored) {
      return [];
    }
  }

  function saveQueue() {
    store.set(QUEUE_KEY, JSON.stringify(state.queue));
  }

  function show(name) {
    for (const [key, view] of Object.entries(views)) view.hidden = key !== name;
  }

  function logout(message) {
    stopTracking();
    state.token = null;
    state.trip = null;
    state.queue = [];
    store.remove(TOKEN_KEY);
    store.remove(QUEUE_KEY);
    notice(message || null);
    showLogin();
  }

  async function showLogin() {
    show('login');
    el.loginPin.value = '';
    try {
      const buses = await api('/v1/driver/buses');
      if (buses.length === 0) {
        replaceChildren(el.loginBus, h('option', { value: '' }, '등록된 차량이 없습니다'));
        notice('로그인할 수 있는 차량이 없습니다. 관리자 화면에서 차량을 먼저 등록해 주세요.');
        return;
      }
      replaceChildren(el.loginBus, buses.map((bus) => h('option', { value: String(bus.id) }, bus.name)));
    } catch (error) {
      notice(error.message);
    }
  }

  /** 서버에 현재 상태(로그인한 차량, 진행 중인 운행)를 물어 화면을 맞춘다. */
  async function loadState(infoMessage) {
    let data;
    try {
      data = await api('/v1/driver/state', { token: state.token });
    } catch (error) {
      if (error.status === 401) {
        logout('로그인이 만료되었습니다. 다시 로그인해 주세요.');
      } else {
        notice(error.message);
      }
      return;
    }
    state.clockOffsetMs = data.serverTimeMs - Date.now();
    state.sendIntervalMs = data.sendIntervalSeconds * 1000;
    state.trip = data.trip;
    notice(infoMessage || null, 'info');

    if (data.trip) {
      el.runBus.textContent = data.busName;
      el.runRoute.textContent = data.trip.routeName;
      show('running');
      startTracking();
    } else {
      stopTracking();
      el.idleBus.textContent = data.busName;
      if (data.routes.length === 0) {
        replaceChildren(el.startRoute, h('option', { value: '' }, '운행할 수 있는 노선이 없습니다'));
      } else {
        replaceChildren(el.startRoute, data.routes.map((r) => h('option', { value: String(r.id) }, r.name)));
      }
      show('idle');
    }
  }

  // ---------- 위치 수집과 전송 ----------
  function startTracking() {
    if (state.sendTimer) return;
    if (!('geolocation' in navigator)) {
      state.gpsError = '이 브라우저는 위치 기능을 지원하지 않습니다';
    } else {
      state.gpsError = null;
      state.watchId = navigator.geolocation.watchPosition(onFix, onGeoError, geoOptions());
    }
    state.sendTimer = setInterval(tick, state.sendIntervalMs);
    state.uiTimer = setInterval(renderStatus, 1000);
    requestWakeLock();
    renderStatus();
  }

  function stopTracking() {
    if (state.watchId !== null) navigator.geolocation.clearWatch(state.watchId);
    clearInterval(state.sendTimer);
    clearInterval(state.uiTimer);
    state.watchId = null;
    state.sendTimer = null;
    state.uiTimer = null;
    state.latestFix = null;
    state.lastQueuedFixTime = null;
    if (state.wakeLock) {
      state.wakeLock.release().catch(() => {});
      state.wakeLock = null;
    }
  }

  function geoOptions() {
    return { enableHighAccuracy: true, maximumAge: 0, timeout: 15000 };
  }

  function onFix(position) {
    const c = position.coords;
    // 일부 기기는 timestamp가 엉뚱한 기준으로 온다. 현재 시각과 크게 다르면 받은 시각을 쓴다.
    const measuredAt = Math.abs(position.timestamp - Date.now()) < 5 * 60 * 1000 ? position.timestamp : Date.now();
    state.latestFix = {
      lat: c.latitude,
      lng: c.longitude,
      speedMps: Number.isFinite(c.speed) ? c.speed : null,
      headingDeg: Number.isFinite(c.heading) ? c.heading : null,
      accuracyM: Number.isFinite(c.accuracy) ? c.accuracy : null,
      deviceTimeMs: measuredAt,
    };
    state.gpsError = null;
  }

  function onGeoError(error) {
    if (error.code === error.PERMISSION_DENIED) {
      state.gpsError = '위치 권한이 꺼져 있습니다. 브라우저 설정에서 허용해 주세요 (미리보기 창 안이라면 새 탭으로 열어 주세요)';
    } else if (error.code === error.POSITION_UNAVAILABLE) {
      state.gpsError = '위치를 확인할 수 없습니다 (GPS 신호 약함)';
    } else {
      state.gpsError = '위치 확인이 지연되고 있습니다';
    }
    renderStatus();
  }

  /** 전송 주기마다: 새로 측정된 위치가 있으면 대기열에 넣고, 대기열을 서버로 보낸다. */
  function tick() {
    const fix = state.latestFix;
    if (fix && fix.deviceTimeMs !== state.lastQueuedFixTime) {
      state.lastQueuedFixTime = fix.deviceTimeMs;
      state.queue.push({
        lat: fix.lat,
        lng: fix.lng,
        speedMps: fix.speedMps,
        headingDeg: fix.headingDeg,
        accuracyM: fix.accuracyM,
        recordedAtMs: Math.round(fix.deviceTimeMs + state.clockOffsetMs),
      });
      if (state.queue.length > MAX_QUEUE) state.queue.splice(0, state.queue.length - MAX_QUEUE);
      saveQueue();
    }
    // 같은 측정값을 새 시각으로 다시 보내지는 않는다. 대신 새 측정을 재촉한다(정차 중에도 신호가 이어지도록).
    if (state.watchId !== null && (!fix || Date.now() - fix.deviceTimeMs > FIX_STALE_MS)) {
      navigator.geolocation.getCurrentPosition(onFix, onGeoError, geoOptions());
    }
    flush();
  }

  /** 대기열 전송. 실패하면 그대로 두고 다음 주기에 다시 보낸다(터널·음영 구간 대비). */
  async function flush() {
    if (state.sending || state.queue.length === 0 || !state.token) return;
    state.sending = true;
    const batch = state.queue.slice(0, BATCH_SIZE);
    try {
      const result = await api('/v1/driver/locations', { method: 'POST', token: state.token, body: { points: batch } });
      state.queue.splice(0, batch.length);
      saveQueue();
      state.lastSentAtMs = Date.now();
      state.clockOffsetMs = result.serverTimeMs - Date.now();
    } catch (error) {
      if (error.status === 401) {
        logout('로그인이 만료되었습니다. 다시 로그인해 주세요.');
      } else if (error.status === 409) {
        // 관리자가 종료했거나 오래 신호가 없어 자동 종료된 경우
        state.queue = [];
        saveQueue();
        stopTracking();
        await loadState('운행이 종료되었습니다. 계속하려면 운행을 다시 시작해 주세요.');
      } else if (error.status === 400) {
        // 서버가 형식 문제로 거부한 묶음을 계속 다시 보내면 대기열이 영영 막힌다.
        state.queue.splice(0, batch.length);
        saveQueue();
      }
      // 그 밖의 오류(네트워크, 5xx)는 대기열을 유지하고 다음 주기에 재시도한다.
    } finally {
      state.sending = false;
      renderStatus();
    }
  }

  function renderStatus() {
    if (views.running.hidden) return;
    const fix = state.latestFix;
    if (state.gpsError) {
      el.gps.textContent = state.gpsError;
      el.gps.className = 'text-danger';
    } else if (!fix) {
      el.gps.textContent = '위치 확인 중…';
      el.gps.className = 'text-warn';
    } else {
      const accuracy = fix.accuracyM != null ? ` (오차 약 ${Math.round(fix.accuracyM)}m)` : '';
      el.gps.textContent = `정상${accuracy}`;
      el.gps.className = 'text-ok';
    }
    el.sent.textContent = state.lastSentAtMs ? formatAgo(Date.now() - state.lastSentAtMs) : '아직 없음';
    el.queue.textContent = `${state.queue.length}건`;
    el.queue.className = state.queue.length > 3 ? 'text-warn' : '';
    if (state.trip) {
      const elapsed = (Date.now() + state.clockOffsetMs - state.trip.startedAtMs) / 1000;
      el.elapsed.textContent = formatDuration(elapsed);
    }
  }

  async function requestWakeLock() {
    if (!('wakeLock' in navigator) || state.wakeLock) return;
    try {
      state.wakeLock = await navigator.wakeLock.request('screen');
      state.wakeLock.addEventListener('release', () => { state.wakeLock = null; });
    } catch (ignored) {
      // 화면 켜짐 유지를 지원하지 않거나 거부된 경우. 안내 문구로 대신한다.
    }
  }

  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && state.sendTimer) {
      requestWakeLock();
      tick();
    }
  });
  window.addEventListener('online', () => { if (state.sendTimer) flush(); });

  // ---------- 버튼 ----------
  el.loginForm.addEventListener('submit', async (event) => {
    event.preventDefault();
    const busId = Number(el.loginBus.value);
    if (!busId) return;
    const button = el.loginForm.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
      const result = await api('/v1/driver/login', { method: 'POST', body: { busId, pin: el.loginPin.value } });
      state.token = result.token;
      store.set(TOKEN_KEY, result.token);
      state.queue = [];
      saveQueue();
      await loadState();
    } catch (error) {
      notice(error.message);
      el.loginPin.value = '';
    } finally {
      button.disabled = false;
    }
  });

  el.startForm.addEventListener('submit', async (event) => {
    event.preventDefault();
    const routeId = Number(el.startRoute.value);
    if (!routeId) return;
    const button = el.startForm.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
      await api('/v1/driver/trips', { method: 'POST', token: state.token, body: { routeId } });
      state.queue = [];
      saveQueue();
      await loadState();
    } catch (error) {
      if (error.status === 401) {
        logout('로그인이 만료되었습니다. 다시 로그인해 주세요.');
      } else if (error.status === 409) {
        // 다른 기기에서 이미 이 차량의 운행을 시작한 경우 등. 서버 상태에 맞춰 화면을 다시 그린다.
        await loadState();
        notice(error.message);
      } else {
        notice(error.message);
      }
    } finally {
      button.disabled = false;
    }
  });

  el.end.addEventListener('click', async () => {
    if (!window.confirm('운행을 종료할까요?')) return;
    el.end.disabled = true;
    try {
      await flush(); // 남은 위치를 한 번 더 보내 본다. 실패해도 종료는 진행한다.
      await api('/v1/driver/trips/current/end', { method: 'POST', token: state.token });
      state.queue = [];
      saveQueue();
      stopTracking();
      await loadState('운행을 종료했습니다. 수고하셨습니다.');
    } catch (error) {
      if (error.status === 401) {
        logout('로그인이 만료되었습니다. 다시 로그인해 주세요.');
      } else {
        notice(`${error.message} 운행이 아직 종료되지 않았습니다. 다시 눌러 주세요.`);
      }
    } finally {
      el.end.disabled = false;
    }
  });

  el.logout.addEventListener('click', () => logout());

  if (state.token) {
    loadState();
  } else {
    showLogin();
  }
})();
