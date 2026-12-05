/* 관리자 화면: 시뮬레이터, 노선·정류장, 차량, 운행 기록, 대기시간 통계 */
(() => {
  'use strict';
  const { h, replaceChildren, notice, store, formatClock, formatDuration, todayInSeoul } = App;

  const TOKEN_KEY = 'shuttle.admin.token';
  const CAMPUS_CENTER = [35.1412, 126.9305];
  const SIM_POLL_MS = 5000;
  const END_REASONS = {
    DRIVER: '기사 종료',
    ADMIN: '관리자 종료',
    SIMULATOR: '시뮬레이터 종료',
    TIMEOUT: '자동 종료 (신호 없음)',
    SERVER_RESTART: '서버 재시작',
  };

  const $ = (id) => document.getElementById(id);
  const state = {
    token: store.get(TOKEN_KEY),
    tab: 'sim',
    routes: [],
    selectedRouteId: null,
    editingRouteId: null,
    editingStopId: null,
    editingBusId: null,
    map: null,
    mapLayer: null,
    mapFittedRouteId: null,
    pickMarker: null,
    simTimer: null,
  };

  // ---------- 공통 ----------
  /** 관리자 API 호출. 로그인이 풀렸으면 로그인 화면으로 돌려보낸다. */
  async function call(path, options = {}) {
    try {
      return await App.api(path, { ...options, token: state.token });
    } catch (error) {
      if (error.status === 401) {
        logout('로그인이 만료되었습니다. 다시 로그인해 주세요.');
        error.handled = true;
      }
      throw error;
    }
  }

  /** 버튼·폼 동작을 감싸 오류를 상단 알림으로 보여 준다. */
  async function run(action, successMessage) {
    try {
      await action();
      notice(successMessage || null, 'info');
    } catch (error) {
      if (!error.handled) notice(error.message);
    }
  }

  function logout(message) {
    state.token = null;
    store.remove(TOKEN_KEY);
    clearInterval(state.simTimer);
    state.simTimer = null;
    $('view-admin').hidden = true;
    $('view-login').hidden = false;
    $('login-pin').value = '';
    notice(message || null);
  }

  async function enter() {
    $('view-login').hidden = true;
    $('view-admin').hidden = false;
    const today = todayInSeoul();
    $('trip-date').value = today;
    $('stats-from').value = today;
    $('stats-to').value = today;
    await run(async () => {
      await loadRoutes();
      await showTab(state.tab);
    });
  }

  async function showTab(tab) {
    state.tab = tab;
    for (const button of document.querySelectorAll('.tab[data-tab]')) {
      const active = button.dataset.tab === tab;
      button.classList.toggle('is-active', active);
      button.setAttribute('aria-selected', String(active));
    }
    for (const panel of document.querySelectorAll('.tab-panel')) {
      panel.hidden = panel.id !== `tab-${tab}`;
    }
    clearInterval(state.simTimer);
    state.simTimer = null;
    if (tab === 'sim') {
      await loadSimulator();
      state.simTimer = setInterval(() => { if (!document.hidden) loadSimulator().catch(() => {}); }, SIM_POLL_MS);
    } else if (tab === 'routes') {
      renderRoutes();
    } else if (tab === 'buses') {
      await loadBuses();
    } else if (tab === 'trips') {
      await loadTrips();
    } else if (tab === 'stats') {
      await loadStats();
    }
  }

  function routeOptions(select, onlyRunnable) {
    const routes = state.routes.filter((r) => !onlyRunnable || (r.active && r.lengthM !== null));
    const previous = select.value;
    if (routes.length === 0) {
      replaceChildren(select, h('option', { value: '' }, '선택할 수 있는 노선이 없습니다'));
      return;
    }
    replaceChildren(select, routes.map((r) => h('option', { value: String(r.id) }, r.name)));
    if (routes.some((r) => String(r.id) === previous)) select.value = previous;
  }

  async function loadRoutes() {
    state.routes = await call('/v1/admin/routes');
    if (!state.routes.some((r) => r.id === state.selectedRouteId)) {
      state.selectedRouteId = state.routes.length > 0 ? state.routes[0].id : null;
    }
    routeOptions($('sim-route'), true);
    routeOptions($('stats-route'), false);
  }

  // ---------- 시뮬레이터 ----------
  async function loadSimulator() {
    renderSimulator(await call('/v1/admin/simulator'));
  }

  function renderSimulator(status) {
    const badge = $('sim-state');
    badge.textContent = status.running ? '실행 중' : '꺼짐';
    badge.className = 'badge ' + (status.running ? 'badge-ok' : 'badge-stale');
    $('sim-start').hidden = status.running;
    $('sim-stop').hidden = !status.running;
    $('sim-route').disabled = status.running;
    $('sim-speed').disabled = status.running;
    if (status.running) {
      $('sim-route').value = String(status.routeId);
      $('sim-speed').value = String(Math.round(status.speedKmh));
    }
    const box = $('sim-buses');
    if (!status.running) {
      replaceChildren(box, h('p', { class: 'muted small' },
        status.virtualBusCount > 0
          ? `가상 차량 ${status.virtualBusCount}대가 준비돼 있습니다. 켜면 ${status.tickMs / 1000}초마다 위치를 보냅니다.`
          : '가상 차량이 없습니다. 차량 탭에서 "가상 차량"을 먼저 등록해 주세요.'));
      return;
    }
    replaceChildren(box, status.buses.map((bus) => h('div', { class: 'sim-bus' },
      h('div', null,
        h('strong', null, bus.busName), ' ',
        h('span', { class: 'badge ' + (bus.muted ? 'badge-danger' : 'badge-ok') }, bus.muted ? '전송 멈춤' : '전송 중')),
      h('button', {
        type: 'button', class: 'btn btn-ghost btn-sm',
        onclick: () => run(async () => {
          renderSimulator(await call(`/v1/admin/simulator/buses/${bus.busId}/mute`, {
            method: 'POST', body: { muted: !bus.muted },
          }));
        }, bus.muted ? null : '전송을 멈췄습니다. 30초가 지나면 학생 화면에 "신호 끊김"으로 표시됩니다.'),
      }, bus.muted ? '신호 복구' : '신호 끊김 시연'))));
  }

  $('sim-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const routeId = Number($('sim-route').value);
    if (!routeId) return;
    run(async () => {
      renderSimulator(await call('/v1/admin/simulator/start', {
        method: 'POST', body: { routeId, speedKmh: Number($('sim-speed').value) },
      }));
    }, '시뮬레이터를 켰습니다. 학생 화면에서 셔틀이 움직이는지 확인해 보세요.');
  });

  $('sim-stop').addEventListener('click', () => run(async () => {
    renderSimulator(await call('/v1/admin/simulator/stop', { method: 'POST' }));
  }, '시뮬레이터를 껐습니다.'));

  // ---------- 노선 ----------
  function selectedRoute() {
    return state.routes.find((r) => r.id === state.selectedRouteId) || null;
  }

  function renderRoutes() {
    const list = $('route-list');
    if (state.routes.length === 0) {
      replaceChildren(list, h('p', { class: 'muted' }, '등록된 노선이 없습니다. 아래에서 노선을 등록해 주세요.'));
    } else {
      replaceChildren(list, state.routes.map((route) => h('div', {
        class: 'list-item' + (route.id === state.selectedRouteId ? ' is-active' : ''),
        role: 'button', tabIndex: 0,
        onclick: () => { state.selectedRouteId = route.id; resetStopForm(); renderRoutes(); },
        onkeydown: (event) => {
          if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); event.currentTarget.click(); }
        },
      },
      h('span', { class: 'swatch', style: `background:${route.color}` }),
      h('div', { class: 'list-main' },
        h('div', { class: 'list-name' }, route.name, ' ',
          route.active ? null : h('span', { class: 'badge badge-stale' }, '운영 중지')),
        h('div', { class: 'muted small' },
          `${route.circular ? '순환' : '편도'} · 정류장 ${route.stops.length}곳`
          + (route.lengthM !== null ? ` · ${(route.lengthM / 1000).toFixed(1)}km` : ' · 정류장 2곳 이상 필요'))),
      h('button', {
        type: 'button', class: 'btn btn-ghost btn-sm',
        onclick: (event) => { event.stopPropagation(); editRoute(route); },
      }, '수정'),
      h('button', {
        type: 'button', class: 'btn btn-ghost btn-sm',
        onclick: (event) => {
          event.stopPropagation();
          if (!window.confirm(`"${route.name}" 노선과 그 정류장을 모두 삭제할까요?`)) return;
          run(async () => {
            await call(`/v1/admin/routes/${route.id}`, { method: 'DELETE' });
            resetRouteForm();
            await loadRoutes();
            renderRoutes();
          }, '노선을 삭제했습니다.');
        },
      }, '삭제'))));
    }
    renderStops();
  }

  function editRoute(route) {
    state.editingRouteId = route.id;
    $('route-form-title').textContent = '노선 수정';
    $('route-submit').textContent = '저장';
    $('route-cancel').hidden = false;
    $('route-name').value = route.name;
    $('route-desc').value = route.description || '';
    $('route-color').value = route.color;
    $('route-circular').checked = route.circular;
    $('route-active').checked = route.active;
    $('route-name').focus();
  }

  function resetRouteForm() {
    state.editingRouteId = null;
    $('route-form').reset();
    $('route-form-title').textContent = '노선 등록';
    $('route-submit').textContent = '등록';
    $('route-cancel').hidden = true;
  }

  $('route-cancel').addEventListener('click', resetRouteForm);

  $('route-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const body = {
      name: $('route-name').value,
      description: $('route-desc').value,
      color: $('route-color').value,
      circular: $('route-circular').checked,
      active: $('route-active').checked,
    };
    const editingId = state.editingRouteId;
    run(async () => {
      if (editingId !== null) {
        await call(`/v1/admin/routes/${editingId}`, { method: 'PUT', body });
      } else {
        const created = await call('/v1/admin/routes', { method: 'POST', body });
        state.selectedRouteId = created.id;
      }
      resetRouteForm();
      await loadRoutes();
      renderRoutes();
    }, editingId !== null ? '노선을 수정했습니다.' : '노선을 등록했습니다. 이어서 정류장을 추가해 주세요.');
  });

  // ---------- 정류장 ----------
  function ensureMap() {
    if (state.map) return;
    state.map = L.map('admin-map').setView(CAMPUS_CENTER, 15);
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> 기여자',
    }).addTo(state.map);
    state.mapLayer = L.layerGroup().addTo(state.map);
    state.map.on('click', (event) => {
      $('stop-lat').value = event.latlng.lat.toFixed(6);
      $('stop-lng').value = event.latlng.lng.toFixed(6);
      showPick(event.latlng);
    });
  }

  function showPick(latlng) {
    if (state.pickMarker) state.map.removeLayer(state.pickMarker);
    state.pickMarker = L.circleMarker(latlng, { radius: 8, color: '#c0282d', fillOpacity: 0.6 }).addTo(state.map);
  }

  function renderStops() {
    const route = selectedRoute();
    $('stop-hint').hidden = route !== null;
    $('stop-editor').hidden = route === null;
    $('stop-title').textContent = route ? `정류장 · ${route.name}` : '정류장';
    if (!route) return;

    ensureMap();
    state.map.invalidateSize();
    state.mapLayer.clearLayers();
    const bounds = [];
    if (route.path.length >= 2) {
      L.polyline(route.path, { color: route.color, weight: 4, opacity: 0.8 }).addTo(state.mapLayer);
      bounds.push(...route.path);
    }
    for (const stop of route.stops) {
      L.circleMarker([stop.lat, stop.lng], { radius: 7, color: route.color, fillColor: '#fff', fillOpacity: 1, weight: 3 })
        .bindTooltip(document.createTextNode(`${stop.seq}. ${stop.name}`))
        .addTo(state.mapLayer);
      bounds.push([stop.lat, stop.lng]);
    }
    if (state.mapFittedRouteId !== route.id && bounds.length > 0) {
      state.map.fitBounds(bounds, { padding: [24, 24], maxZoom: 17 });
      state.mapFittedRouteId = route.id;
    }

    const rows = route.stops.map((stop) => h('tr', null,
      h('td', { class: 'num' }, stop.seq),
      h('td', null, stop.name),
      h('td', { class: 'num' }, stop.lat.toFixed(6)),
      h('td', { class: 'num' }, stop.lng.toFixed(6)),
      h('td', { class: 'actions' },
        h('button', { type: 'button', class: 'btn btn-ghost btn-sm', onclick: () => editStop(stop) }, '수정'),
        h('button', {
          type: 'button', class: 'btn btn-ghost btn-sm',
          onclick: () => {
            if (!window.confirm(`"${stop.name}" 정류장을 삭제할까요?`)) return;
            run(async () => {
              await call(`/v1/admin/stops/${stop.id}`, { method: 'DELETE' });
              resetStopForm();
              await loadRoutes();
              renderRoutes();
            }, '정류장을 삭제했습니다.');
          },
        }, '삭제'))));
    replaceChildren($('stop-rows'), rows.length > 0
      ? rows
      : h('tr', null, h('td', { colSpan: 5, class: 'muted' }, '정류장이 없습니다. 아래에서 추가해 주세요.')));
    $('path-reset').hidden = !route.customPath;
  }

  function editStop(stop) {
    state.editingStopId = stop.id;
    $('stop-form-title').textContent = '정류장 수정';
    $('stop-submit').textContent = '저장';
    $('stop-cancel').hidden = false;
    $('stop-name').value = stop.name;
    $('stop-seq').value = String(stop.seq);
    $('stop-lat').value = String(stop.lat);
    $('stop-lng').value = String(stop.lng);
    showPick([stop.lat, stop.lng]);
    $('stop-name').focus();
  }

  function resetStopForm() {
    state.editingStopId = null;
    $('stop-form').reset();
    $('stop-form-title').textContent = '정류장 추가';
    $('stop-submit').textContent = '추가';
    $('stop-cancel').hidden = true;
    if (state.pickMarker) {
      state.map.removeLayer(state.pickMarker);
      state.pickMarker = null;
    }
  }

  $('stop-cancel').addEventListener('click', resetStopForm);

  $('stop-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const route = selectedRoute();
    if (!route) return;
    const seqText = $('stop-seq').value.trim();
    const body = {
      name: $('stop-name').value,
      lat: Number($('stop-lat').value),
      lng: Number($('stop-lng').value),
      seq: seqText === '' ? null : Number(seqText),
    };
    const editingId = state.editingStopId;
    run(async () => {
      if (editingId !== null) {
        if (body.seq === null) throw new Error('정류장 순서를 입력해 주세요');
        await call(`/v1/admin/stops/${editingId}`, { method: 'PUT', body });
      } else {
        await call(`/v1/admin/routes/${route.id}/stops`, { method: 'POST', body });
      }
      resetStopForm();
      await loadRoutes();
      renderRoutes();
    }, editingId !== null ? '정류장을 수정했습니다.' : '정류장을 추가했습니다.');
  });

  $('path-reset').addEventListener('click', () => {
    const route = selectedRoute();
    if (!route) return;
    if (!window.confirm('도로를 따라 그린 경로를 지우고 정류장을 직선으로 이은 경로로 바꿉니다. 되돌릴 수 없습니다. 계속할까요?')) return;
    run(async () => {
      await call(`/v1/admin/routes/${route.id}/path/reset`, { method: 'POST' });
      await loadRoutes();
      renderRoutes();
    }, '경로를 정류장 직선 연결로 바꿨습니다.');
  });

  // ---------- 차량 ----------
  async function loadBuses() {
    const buses = await call('/v1/admin/buses');
    const rows = buses.map((bus) => h('tr', null,
      h('td', null, bus.name),
      h('td', null, bus.plateNumber || '-'),
      h('td', null, h('span', { class: 'badge' + (bus.simulated ? ' badge-warn' : '') }, bus.simulated ? '가상' : '실제')),
      h('td', null, h('span', { class: 'badge ' + (bus.active ? 'badge-ok' : 'badge-stale') }, bus.active ? '사용 중' : '사용 중지')),
      h('td', { class: 'actions' },
        h('button', { type: 'button', class: 'btn btn-ghost btn-sm', onclick: () => editBus(bus) }, '수정'),
        h('button', {
          type: 'button', class: 'btn btn-ghost btn-sm',
          onclick: () => {
            if (!window.confirm(`"${bus.name}" 차량을 삭제할까요?`)) return;
            run(async () => {
              await call(`/v1/admin/buses/${bus.id}`, { method: 'DELETE' });
              resetBusForm();
              await loadBuses();
            }, '차량을 삭제했습니다.');
          },
        }, '삭제'))));
    replaceChildren($('bus-rows'), rows.length > 0
      ? rows
      : h('tr', null, h('td', { colSpan: 5, class: 'muted' }, '등록된 차량이 없습니다.')));
  }

  function editBus(bus) {
    state.editingBusId = bus.id;
    $('bus-form-title').textContent = '차량 수정';
    $('bus-submit').textContent = '저장';
    $('bus-cancel').hidden = false;
    $('bus-name').value = bus.name;
    $('bus-plate').value = bus.plateNumber || '';
    $('bus-pin').value = '';
    $('bus-sim-wrap').hidden = true;           // 실제/가상 구분은 등록 후 바꿀 수 없다.
    $('bus-pin-wrap').hidden = bus.simulated;
    $('bus-pin-label').textContent = '새 기사 PIN (바꾸지 않으려면 비워 두세요)';
    $('bus-active-wrap').hidden = false;
    $('bus-active').checked = bus.active;
    $('bus-name').focus();
  }

  function resetBusForm() {
    state.editingBusId = null;
    $('bus-form').reset();
    $('bus-form-title').textContent = '차량 등록';
    $('bus-submit').textContent = '등록';
    $('bus-cancel').hidden = true;
    $('bus-sim-wrap').hidden = false;
    $('bus-pin-wrap').hidden = false;
    $('bus-pin-label').textContent = '기사 PIN (숫자 4~8자리)';
    $('bus-active-wrap').hidden = true;
  }

  $('bus-cancel').addEventListener('click', resetBusForm);
  $('bus-sim').addEventListener('change', () => { $('bus-pin-wrap').hidden = $('bus-sim').checked; });

  $('bus-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const pin = $('bus-pin').value.trim();
    const editingId = state.editingBusId;
    const simulated = $('bus-sim').checked;
    const body = {
      name: $('bus-name').value,
      plateNumber: $('bus-plate').value,
      pin: pin === '' || (editingId === null && simulated) ? null : pin,
    };
    run(async () => {
      if (editingId !== null) {
        body.active = $('bus-active').checked;
        await call(`/v1/admin/buses/${editingId}`, { method: 'PUT', body });
      } else {
        body.simulated = simulated;
        if (!simulated && body.pin === null) throw new Error('기사 PIN을 입력해 주세요 (숫자 4~8자리)');
        await call('/v1/admin/buses', { method: 'POST', body });
      }
      resetBusForm();
      await loadBuses();
    }, editingId !== null ? '차량 정보를 수정했습니다.' : '차량을 등록했습니다.');
  });

  // ---------- 운행 기록 ----------
  async function loadTrips() {
    const date = $('trip-date').value;
    const trips = await call(`/v1/admin/trips?date=${encodeURIComponent(date)}`);
    const rows = trips.map((trip) => {
      const open = trip.endedAtMs === null;
      const seconds = ((open ? Date.now() : trip.endedAtMs) - trip.startedAtMs) / 1000;
      return h('tr', null,
        h('td', null, trip.busName, trip.simulated ? h('span', { class: 'badge badge-warn', style: 'margin-left:.35rem' }, '가상') : null),
        h('td', { class: 'wrap' }, trip.routeName),
        h('td', { class: 'num' }, formatClock(trip.startedAtMs)),
        h('td', { class: 'num' }, open ? h('span', { class: 'badge badge-ok' }, '운행 중') : formatClock(trip.endedAtMs)),
        h('td', { class: 'num' }, formatDuration(seconds)),
        h('td', null, open ? '-' : (END_REASONS[trip.endReason] || trip.endReason || '-')),
        h('td', { class: 'num' }, `${trip.locationCount.toLocaleString('ko-KR')}건`),
        h('td', { class: 'actions' }, open ? h('button', {
          type: 'button', class: 'btn btn-ghost btn-sm',
          onclick: () => {
            if (!window.confirm(`${trip.busName}의 운행을 강제로 종료할까요?`)) return;
            run(async () => {
              await call(`/v1/admin/trips/${trip.tripId}/end`, { method: 'POST' });
              await loadTrips();
            }, '운행을 종료했습니다.');
          },
        }, '강제 종료') : null));
    });
    replaceChildren($('trip-rows'), rows.length > 0
      ? rows
      : h('tr', null, h('td', { colSpan: 8, class: 'muted' }, '이 날짜에 시작한 운행이 없습니다.')));
  }

  $('trip-date').addEventListener('change', () => { if ($('trip-date').value) run(loadTrips); });

  // ---------- 통계 ----------
  async function loadStats() {
    const routeId = Number($('stats-route').value);
    if (!routeId) {
      replaceChildren($('stats-rows'), h('tr', null, h('td', { colSpan: 5, class: 'muted' }, '노선을 먼저 등록해 주세요.')));
      return;
    }
    const query = `routeId=${routeId}&from=${encodeURIComponent($('stats-from').value)}&to=${encodeURIComponent($('stats-to').value)}`;
    const stats = await call(`/v1/admin/stats/stop-wait?${query}`);
    const rows = stats.stops.map((stop) => h('tr', null,
      h('td', { class: 'num' }, stop.seq),
      h('td', null, stop.stopName),
      h('td', { class: 'num' }, `${stop.visits}회`),
      h('td', { class: 'num' }, stop.avgHeadwaySeconds === null ? '-' : formatDuration(stop.avgHeadwaySeconds)),
      h('td', { class: 'num' }, stop.avgWaitSeconds === null
        ? h('span', { class: 'muted' }, '자료 부족')
        : h('strong', null, formatDuration(stop.avgWaitSeconds)))));
    replaceChildren($('stats-rows'), rows.length > 0
      ? rows
      : h('tr', null, h('td', { colSpan: 5, class: 'muted' }, '이 노선에 정류장이 없습니다.')));
    $('stats-note').textContent =
      `정류장 반경 ${stats.stopRadiusMeters}m 안에 셔틀이 들어온 시각을 도착으로 보고, 연이은 도착 사이 간격(배차 간격)으로 `
      + `아무 때나 정류장에 온 승객의 평균 대기시간을 계산합니다. ${stats.maxHeadwayMinutes}분을 넘는 간격은 운행 공백으로 보고 뺍니다. `
      + '도착이 2회 미만이면 "자료 부족"으로 표시됩니다.';
  }

  $('stats-form').addEventListener('submit', (event) => {
    event.preventDefault();
    run(loadStats);
  });

  // ---------- 로그인 · 탭 ----------
  for (const button of document.querySelectorAll('.tab[data-tab]')) {
    button.addEventListener('click', () => run(() => showTab(button.dataset.tab)));
  }
  $('logout-btn').addEventListener('click', () => logout());

  $('login-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const button = $('login-form').querySelector('button[type="submit"]');
    button.disabled = true;
    try {
      const result = await App.api('/v1/admin/login', { method: 'POST', body: { pin: $('login-pin').value } });
      state.token = result.token;
      store.set(TOKEN_KEY, result.token);
      notice(null);
      await enter();
    } catch (error) {
      notice(error.message);
      $('login-pin').value = '';
    } finally {
      button.disabled = false;
    }
  });

  if (state.token) {
    enter();
  } else {
    $('view-login').hidden = false;
  }
})();
