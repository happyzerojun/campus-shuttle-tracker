/* 학생 화면: 지도에 셔틀 위치를 실시간으로 표시하고, 정류장별 도착 예상 시간을 보여 준다. */
(() => {
  'use strict';
  const { api, h, replaceChildren, formatAgo, formatDistance } = App;

  const CAMPUS_CENTER = [35.1412, 126.9305];
  const TOPIC = '/topic/buses';
  const POLL_INTERVAL_MS = 5000;      // 웹소켓이 끊겼을 때의 대체 폴링 주기
  const RESYNC_INTERVAL_MS = 60000;   // 연결돼 있어도 가끔 전체 상태를 다시 맞춘다(놓친 이벤트 복구)
  const MOVE_ANIMATION_MS = 2800;
  const ARRIVING_SECONDS = 45;
  const AT_STOP_METERS = 30;

  const state = {
    routes: new Map(),       // routeId -> route
    stops: new Map(),        // stopId -> { stop, route, marker }
    buses: new Map(),        // busId -> { view, marker, frame }
    endedTrips: new Set(),   // 종료 알림을 받은 운행. 뒤늦게 온 위치 메시지를 무시하는 데 쓴다.
    selectedStopId: null,
    serverOffsetMs: 0,       // 서버 시계 - 이 기기 시계
    staleAfterMs: 30000,
    connected: false,
    offline: false,
    fitted: false,
    routesLoaded: false,
  };

  // ---------- 지도 ----------
  const map = L.map('map', { zoomControl: false }).setView(CAMPUS_CENTER, 16);
  L.control.zoom({ position: 'topright' }).addTo(map);
  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> 기여자',
  }).addTo(map);
  const routeLayer = L.layerGroup().addTo(map);
  const busLayer = L.layerGroup().addTo(map);

  const chipsEl = document.getElementById('stop-chips');
  const sheetEl = document.getElementById('sheet-body');
  const connEl = document.getElementById('conn');

  const BUS_ICON_HTML = '<div class="bus-pin"><div class="bus-heading"></div><div class="bus-body">'
    + '<svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path fill="currentColor" d="M5 4.5A2.5 2.5 0 0 1 7.5 2h9A2.5 2.5 0 0 1 19 4.5V17a2 2 0 0 1-1 1.73V20a1 1 0 0 1-1 1h-1a1 1 0 0 1-1-1v-1H9v1a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-1.27A2 2 0 0 1 5 17V4.5Zm2 .5v6h10V5H7Zm1.5 11.5a1.25 1.25 0 1 0 0-2.5 1.25 1.25 0 0 0 0 2.5Zm7 0a1.25 1.25 0 1 0 0-2.5 1.25 1.25 0 0 0 0 2.5Z"/></svg>'
    + '</div><div class="bus-label"></div></div>';

  function serverNow() {
    return Date.now() + state.serverOffsetMs;
  }

  function isStale(view) {
    return view.receivedAtMs != null && serverNow() - view.receivedAtMs > state.staleAfterMs;
  }

  // ---------- 노선 · 정류장 ----------
  async function loadRoutes() {
    const routes = await api('/v1/routes');
    state.routes.clear();
    state.stops.clear();
    routeLayer.clearLayers();
    const bounds = [];
    for (const route of routes) {
      state.routes.set(route.id, route);
      if (route.path.length >= 2) {
        L.polyline(route.path, { color: route.color, weight: 5, opacity: 0.85, lineJoin: 'round' }).addTo(routeLayer);
        bounds.push(...route.path);
      }
      for (const stop of route.stops) {
        const marker = L.marker([stop.lat, stop.lng], {
          icon: L.divIcon({ className: 'stop-marker', html: '<div class="stop-pin"></div>', iconSize: [26, 26], iconAnchor: [13, 13] }),
          keyboard: true,
          title: stop.name,
          zIndexOffset: 100,
        }).addTo(routeLayer);
        marker.getElement().querySelector('.stop-pin').textContent = String(stop.seq);
        marker.bindTooltip(document.createTextNode(stop.name), {
          permanent: true, direction: 'right', offset: [12, 0], className: 'stop-label',
        });
        marker.on('click', () => selectStop(stop.id));
        state.stops.set(stop.id, { stop, route, marker });
        bounds.push([stop.lat, stop.lng]);
      }
    }
    if (state.selectedStopId !== null && !state.stops.has(state.selectedStopId)) {
      state.selectedStopId = null;
    }
    if (!state.fitted && bounds.length > 0) {
      // 정류장 이름표가 오른쪽으로 붙으므로 오른쪽 여백을 더 둔다.
      map.fitBounds(bounds, { paddingTopLeft: [28, 48], paddingBottomRight: [120, 28] });
      state.fitted = true;
    }
    state.routesLoaded = true;
    renderChips();
    renderSheet();
  }

  function selectStop(stopId) {
    state.selectedStopId = state.selectedStopId === stopId ? null : stopId;
    renderChips();
    renderSheet();
    const selected = state.stops.get(state.selectedStopId);
    if (selected) map.panTo([selected.stop.lat, selected.stop.lng]);
  }

  function renderChips() {
    const chips = [];
    for (const { stop } of state.stops.values()) {
      const active = stop.id === state.selectedStopId;
      chips.push(h('button', {
        type: 'button', class: 'chip' + (active ? ' is-active' : ''), role: 'tab', 'aria-selected': String(active),
        onclick: () => selectStop(stop.id),
      }, stop.name));
    }
    replaceChildren(chipsEl, chips);
    for (const { stop, marker } of state.stops.values()) {
      const pin = marker.getElement() && marker.getElement().querySelector('.stop-pin');
      if (pin) pin.classList.toggle('is-active', stop.id === state.selectedStopId);
    }
  }

  // ---------- 버스 ----------
  function upsertBus(view) {
    let entry = state.buses.get(view.busId);
    if (entry && entry.view.tripId === view.tripId && entry.view.recordedAtMs != null
        && view.recordedAtMs != null && view.recordedAtMs < entry.view.recordedAtMs) {
      return; // 순서가 뒤바뀌어 늦게 도착한 더 오래된 위치
    }
    if (!entry) {
      entry = { view, marker: null, frame: null };
      state.buses.set(view.busId, entry);
    }
    entry.view = view;
    if (view.lat == null || view.lng == null) return;

    if (!entry.marker) {
      entry.marker = L.marker([view.lat, view.lng], {
        icon: L.divIcon({ className: 'bus-marker', html: BUS_ICON_HTML, iconSize: [44, 44], iconAnchor: [22, 22] }),
        interactive: false,
        zIndexOffset: 1000,
      }).addTo(busLayer);
    } else {
      moveMarker(entry, view.lat, view.lng);
    }
    styleBusMarker(entry);
  }

  function removeBus(busId) {
    const entry = state.buses.get(busId);
    if (!entry) return;
    if (entry.frame) cancelAnimationFrame(entry.frame);
    if (entry.marker) busLayer.removeLayer(entry.marker);
    state.buses.delete(busId);
  }

  function moveMarker(entry, lat, lng) {
    const from = entry.marker.getLatLng();
    const to = L.latLng(lat, lng);
    if (entry.frame) cancelAnimationFrame(entry.frame);
    // 화면이 숨겨져 있거나 너무 멀리 뛰었으면(신호 복구 등) 미끄러지지 않고 바로 옮긴다.
    if (document.hidden || map.distance(from, to) > 400) {
      entry.marker.setLatLng(to);
      return;
    }
    const startedAt = performance.now();
    const step = (now) => {
      const t = Math.min(1, (now - startedAt) / MOVE_ANIMATION_MS);
      entry.marker.setLatLng([from.lat + (to.lat - from.lat) * t, from.lng + (to.lng - from.lng) * t]);
      entry.frame = t < 1 ? requestAnimationFrame(step) : null;
    };
    entry.frame = requestAnimationFrame(step);
  }

  function styleBusMarker(entry) {
    const root = entry.marker && entry.marker.getElement();
    if (!root) return;
    const pin = root.querySelector('.bus-pin');
    const stale = isStale(entry.view);
    pin.classList.toggle('is-stale', stale);
    pin.classList.toggle('no-heading', entry.view.headingDeg == null);
    if (entry.view.headingDeg != null) {
      root.querySelector('.bus-heading').style.transform = `rotate(${entry.view.headingDeg}deg)`;
    }
    root.querySelector('.bus-label').textContent = stale ? `${entry.view.busName} · 신호 끊김` : entry.view.busName;
  }

  // ---------- 도착 예상 ----------
  /**
   * 남은 거리(노선을 따라 잰 거리)와 서버가 계산한 최근 속도로 도착까지 걸릴 시간을 구한다.
   * @returns null(계산 불가) | { passed: true } | { distanceM, seconds, atStop }
   */
  function estimate(view, route, stop) {
    if (view.offsetM == null || stop.offsetM == null || route.lengthM == null) return null;
    let distance = stop.offsetM - view.offsetM;
    if (route.circular) {
      distance = ((distance % route.lengthM) + route.lengthM) % route.lengthM;
      // 정류장에 서 있는데 GPS 오차로 살짝 지나친 것으로 잡히면 "한 바퀴 남음"이 되지 않게 한다.
      if (route.lengthM - distance < AT_STOP_METERS) distance = 0;
    } else if (distance < -AT_STOP_METERS) {
      return { passed: true };
    }
    distance = Math.max(0, distance);
    return { distanceM: distance, seconds: distance / view.etaSpeedMps, atStop: distance < AT_STOP_METERS };
  }

  function etaText(est) {
    if (est.atStop) return '정류장 도착';
    if (est.seconds < ARRIVING_SECONDS) return '곧 도착';
    return `약 ${Math.ceil(est.seconds / 60)}분`;
  }

  function nextStopOf(view, route) {
    let best = null;
    for (const stop of route.stops) {
      const est = estimate(view, route, stop);
      if (!est || est.passed) continue;
      if (!best || est.distanceM < best.est.distanceM) best = { stop, est };
    }
    return best;
  }

  function signalText(view) {
    if (view.receivedAtMs == null) return '위치 수신 대기 중';
    return `${formatAgo(serverNow() - view.receivedAtMs)} 수신`;
  }

  // ---------- 아래 패널 ----------
  function renderSheet() {
    const selected = state.stops.get(state.selectedStopId);
    if (selected) {
      renderStop(selected.stop, selected.route);
    } else {
      renderOverview();
    }
  }

  function renderOverview() {
    const buses = [...state.buses.values()].map((e) => e.view).sort((a, b) => a.busName.localeCompare(b.busName, 'ko'));
    const title = h('div', { class: 'sheet-title' },
      h('h2', null, buses.length > 0 ? `운행 중 ${buses.length}대` : '운행 중인 셔틀 없음'),
      h('span', { class: 'muted' }, state.stops.size > 0 ? '정류장을 누르면 도착 예상 시간이 나옵니다' : ''));
    if (state.routes.size === 0) {
      replaceChildren(sheetEl, title, h('p', { class: 'empty' }, '등록된 노선이 없습니다.'));
      return;
    }
    if (buses.length === 0) {
      replaceChildren(sheetEl, title, h('p', { class: 'empty' }, '지금은 운행 중인 셔틀이 없습니다.'));
      return;
    }
    const rows = buses.map((view) => {
      const route = state.routes.get(view.routeId);
      const stale = isStale(view);
      const next = route && !stale ? nextStopOf(view, route) : null;
      return h('li', { class: stale ? 'is-stale' : '' },
        h('div', { class: 'row-main' },
          h('div', { class: 'row-name' }, view.busName, stale ? h('span', { class: 'badge badge-stale' }, '신호 끊김') : null),
          h('div', { class: 'row-sub' }, `${route ? route.name : '노선 정보 없음'} · ${signalText(view)}`)),
        h('div', { class: 'row-eta' },
          next ? h('div', { class: 'row-sub' }, '다음 정류장') : null,
          next ? h('div', null, h('strong', null, next.stop.name), ` · ${etaText(next.est)}`) : null));
    });
    replaceChildren(sheetEl, title, h('ul', { class: 'rows' }, rows));
  }

  function renderStop(stop, route) {
    const arrivals = [];
    for (const { view } of state.buses.values()) {
      if (view.routeId !== route.id) continue;
      arrivals.push({ view, est: estimate(view, route, stop), stale: isStale(view) });
    }
    // 도착이 빠른 순. 계산할 수 없거나 이미 지나간 버스는 뒤로.
    const sortKey = (a) => (a.est && !a.est.passed ? a.est.seconds : Number.MAX_VALUE);
    arrivals.sort((a, b) => sortKey(a) - sortKey(b));

    const title = h('div', { class: 'sheet-title' },
      h('h2', null, `${stop.name} 정류장`),
      h('span', { class: 'muted' }, route.name));
    if (arrivals.length === 0) {
      replaceChildren(sheetEl, title, h('p', { class: 'empty' }, '이 노선에 운행 중인 셔틀이 없습니다.'));
      return;
    }
    const rows = arrivals.map(({ view, est, stale }) => {
      let big;
      let sub;
      if (!est) {
        big = '-';
        sub = signalText(view);
      } else if (est.passed) {
        big = '지나감';
        sub = '이번 운행에서는 이미 지나갔습니다';
      } else {
        big = etaText(est);
        const basis = view.speedSource === 'RECENT' ? '최근 속도 기준' : '평균 속도로 추정';
        sub = est.atStop ? '정류장 부근에 있습니다' : `${formatDistance(est.distanceM)} 남음 · ${basis}`;
      }
      const soon = est && !est.passed && (est.atStop || est.seconds < ARRIVING_SECONDS);
      return h('li', { class: stale ? 'is-stale' : '' },
        h('div', { class: 'row-main' },
          h('div', { class: 'row-name' }, view.busName, stale ? h('span', { class: 'badge badge-stale' }, '신호 끊김') : null),
          h('div', { class: 'row-sub' }, stale ? `${signalText(view)} · 마지막 위치 기준이라 부정확할 수 있습니다` : sub)),
        h('div', { class: 'row-eta' }, h('div', { class: 'eta-big' + (soon && !stale ? ' eta-soon' : '') }, big)));
    });
    replaceChildren(sheetEl, title, h('ul', { class: 'rows' }, rows));
  }

  // ---------- 서버와 맞추기 ----------
  async function loadSnapshot() {
    try {
      const snapshot = await api('/v1/live');
      state.serverOffsetMs = snapshot.serverTimeMs - Date.now();
      state.staleAfterMs = snapshot.staleAfterSeconds * 1000;
      const alive = new Set();
      for (const view of snapshot.buses) {
        alive.add(view.busId);
        state.endedTrips.delete(view.tripId);
        const current = state.buses.get(view.busId);
        if (current && current.view.tripId !== view.tripId) removeBus(view.busId);
        upsertBus(view);
      }
      for (const busId of [...state.buses.keys()]) {
        if (!alive.has(busId)) removeBus(busId);
      }
      state.offline = false;
    } catch (error) {
      state.offline = true;
    }
    renderConnection();
    renderSheet();
  }

  function onLiveEvent(event) {
    state.serverOffsetMs = event.serverTimeMs - Date.now();
    if (event.type === 'TRIP_ENDED') {
      state.endedTrips.add(event.tripId);
      const current = state.buses.get(event.busId);
      if (current && current.view.tripId === event.tripId) removeBus(event.busId);
    } else if (event.type === 'ROUTES_CHANGED') {
      scheduleRouteReload();
      return;
    } else {
      // 위치는 여러 버스가 한 메시지(buses)로 묶여 오고, 운행 시작은 한 대(bus)씩 온다.
      const buses = event.buses || (event.bus ? [event.bus] : []);
      for (const bus of buses) {
        if (state.endedTrips.has(bus.tripId)) continue;
        const current = state.buses.get(bus.busId);
        if (current && current.view.tripId !== bus.tripId) removeBus(bus.busId);
        upsertBus(bus);
      }
    }
    renderSheet();
  }

  let routeReloadTimer = null;
  function scheduleRouteReload() {
    clearTimeout(routeReloadTimer);
    routeReloadTimer = setTimeout(async () => {
      try {
        await loadRoutes();
        await loadSnapshot();
      } catch (error) {
        state.offline = true;
        renderConnection();
      }
    }, 400);
  }

  function renderConnection() {
    if (state.connected && !state.offline) {
      connEl.className = 'conn conn-ok';
      connEl.textContent = '실시간 연결됨';
    } else if (!state.offline) {
      connEl.className = 'conn conn-wait';
      connEl.textContent = '재연결 중 · 5초마다 갱신';
    } else {
      connEl.className = 'conn conn-off';
      connEl.textContent = '서버에 연결할 수 없음';
    }
  }

  function connectSocket() {
    const scheme = window.location.protocol === 'https:' ? 'wss://' : 'ws://';
    const client = new StompJs.Client({
      brokerURL: scheme + window.location.host + App.url('/ws'),
      reconnectDelay: 3000,
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
      onConnect: () => {
        state.connected = true;
        client.subscribe(TOPIC, (message) => onLiveEvent(JSON.parse(message.body)));
        // 끊겨 있던 동안의 변화는 메시지로 다시 오지 않으므로 전체 상태를 새로 받는다.
        loadSnapshot();
      },
      onWebSocketClose: () => {
        state.connected = false;
        renderConnection();
      },
    });
    client.activate();
  }

  // 웹소켓이 끊긴 동안에는 폴링으로 버틴다. 처음에 노선을 못 받았다면 여기서 다시 시도한다.
  setInterval(() => {
    if (document.hidden) return;
    if (!state.routesLoaded) scheduleRouteReload();
    else if (!state.connected) loadSnapshot();
  }, POLL_INTERVAL_MS);
  setInterval(() => { if (state.connected && !document.hidden) loadSnapshot(); }, RESYNC_INTERVAL_MS);
  document.addEventListener('visibilitychange', () => { if (!document.hidden) loadSnapshot(); });

  // "신호 끊김" 여부와 "n초 전" 표시는 메시지가 오지 않아도 시간이 흐르면 바뀌어야 한다.
  setInterval(() => {
    for (const entry of state.buses.values()) styleBusMarker(entry);
    renderSheet();
  }, 1000);

  (async () => {
    try {
      await loadRoutes();
    } catch (error) {
      state.offline = true;
      replaceChildren(sheetEl, h('p', { class: 'empty' }, error.message));
    }
    await loadSnapshot();
    connectSocket();
  })();
})();
