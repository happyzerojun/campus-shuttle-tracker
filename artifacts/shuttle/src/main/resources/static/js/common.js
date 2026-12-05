/* 세 화면이 함께 쓰는 작은 도우미 모음 */
window.App = (() => {
  'use strict';

  // 서버가 배치된 경로(context path). 항상 '/'로 끝난다.
  const base = (document.querySelector('meta[name="base-path"]').content || '/').replace(/\/?$/, '/');
  const REQUEST_TIMEOUT_MS = 10000;
  const ZONE = 'Asia/Seoul';

  function url(path) {
    return base + String(path).replace(/^\//, '');
  }

  /**
   * JSON API 호출. 실패하면 사용자에게 보여 줄 한국어 메시지를 가진 Error를 던진다.
   * err.status: HTTP 상태(네트워크 오류면 없음), err.network: 서버에 닿지 못했는지
   */
  async function api(path, options = {}) {
    const headers = { Accept: 'application/json' };
    if (options.body !== undefined) headers['Content-Type'] = 'application/json';
    if (options.token) headers.Authorization = 'Bearer ' + options.token;

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
    let response;
    try {
      response = await fetch(url(path), {
        method: options.method || 'GET',
        headers,
        body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
        cache: 'no-store',
        signal: controller.signal,
      });
    } catch (cause) {
      const error = new Error('서버에 연결하지 못했습니다. 네트워크 상태를 확인해 주세요');
      error.network = true;
      throw error;
    } finally {
      clearTimeout(timer);
    }

    const text = await response.text();
    let data = null;
    if (text) {
      try { data = JSON.parse(text); } catch (ignored) { data = null; }
    }
    if (!response.ok) {
      const error = new Error((data && data.message) || `요청을 처리하지 못했습니다 (HTTP ${response.status})`);
      error.status = response.status;
      throw error;
    }
    return data;
  }

  /** DOM 생성 도우미. 문자열은 항상 텍스트 노드로 들어가므로 HTML로 해석되지 않는다. */
  function h(tag, props, ...children) {
    const el = document.createElement(tag);
    if (props) {
      for (const [key, value] of Object.entries(props)) {
        if (value === null || value === undefined || value === false) continue;
        if (key === 'class') el.className = value;
        else if (key === 'dataset') Object.assign(el.dataset, value);
        else if (key.startsWith('on') && typeof value === 'function') el.addEventListener(key.slice(2), value);
        else if (key in el && key !== 'list' && key !== 'form') el[key] = value;
        else el.setAttribute(key, value === true ? '' : value);
      }
    }
    for (const child of children.flat()) {
      if (child === null || child === undefined || child === false) continue;
      el.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
    return el;
  }

  function replaceChildren(el, ...children) {
    el.replaceChildren(...children.flat().filter((c) => c !== null && c !== undefined && c !== false));
  }

  const timeFormat = new Intl.DateTimeFormat('ko-KR', {
    timeZone: ZONE, hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
  });

  /** 시각(ms)을 한국 시간 HH:mm:ss로 */
  function formatClock(ms) {
    return timeFormat.format(new Date(ms));
  }

  /** 오늘 날짜(한국 시간)를 YYYY-MM-DD로 */
  function todayInSeoul() {
    return new Intl.DateTimeFormat('sv-SE', { timeZone: ZONE }).format(new Date());
  }

  /** 초 단위 길이를 "3분 20초" 같은 말로 */
  function formatDuration(seconds) {
    const s = Math.max(0, Math.round(seconds));
    if (s < 60) return `${s}초`;
    const m = Math.floor(s / 60);
    if (m < 60) return s % 60 === 0 ? `${m}분` : `${m}분 ${s % 60}초`;
    const hours = Math.floor(m / 60);
    return m % 60 === 0 ? `${hours}시간` : `${hours}시간 ${m % 60}분`;
  }

  /** 경과 시간을 "방금", "12초 전", "3분 전"으로 */
  function formatAgo(ms) {
    const s = Math.max(0, Math.round(ms / 1000));
    if (s < 5) return '방금';
    if (s < 60) return `${s}초 전`;
    if (s < 3600) return `${Math.floor(s / 60)}분 전`;
    return `${Math.floor(s / 3600)}시간 전`;
  }

  function formatDistance(meters) {
    if (meters < 1000) return `${Math.max(10, Math.round(meters / 10) * 10)}m`;
    return `${(meters / 1000).toFixed(1)}km`;
  }

  /** 화면 상단 알림. message가 없으면 숨긴다. */
  function notice(message, kind) {
    const el = document.getElementById('notice');
    if (!el) return;
    if (!message) {
      el.hidden = true;
      el.textContent = '';
      return;
    }
    el.textContent = message;
    el.classList.toggle('is-info', kind === 'info');
    el.hidden = false;
  }

  /** localStorage를 쓸 수 없는 환경(사생활 보호 모드 등)에서도 죽지 않는 저장소 */
  const store = {
    get(key) {
      try { return window.localStorage.getItem(key); } catch (ignored) { return null; }
    },
    set(key, value) {
      try { window.localStorage.setItem(key, value); } catch (ignored) { /* 저장 못 해도 동작은 계속 */ }
    },
    remove(key) {
      try { window.localStorage.removeItem(key); } catch (ignored) { /* 무시 */ }
    },
  };

  return {
    base, url, api, h, replaceChildren, notice, store,
    formatClock, todayInSeoul, formatDuration, formatAgo, formatDistance,
  };
})();
