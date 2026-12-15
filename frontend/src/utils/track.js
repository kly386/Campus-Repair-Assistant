import { getAccessToken, getClientFingerprint } from '../auth/session';

/**
 * 前端埋点 SDK
 *
 * 设计要点（对应课程 PPT「Web 应用定时器」的坑）：
 * 1. 停留时长不用 setInterval 计时：后台标签页会被浏览器节流降频，计时必然失真。
 *    这里用「进入时间戳 → 离开时 Date.now() 差值」，配合 visibilitychange / pagehide 上报。
 * 2. 页面卸载时的可靠上报：没有用 navigator.sendBeacon，因为 sendBeacon 无法携带
 *    自定义请求头，而本项目的接口鉴权依赖 Authorization + X-Client-Fingerprint 两个头，
 *    beacon 请求会被 AuthInterceptor 直接拒绝（401）。
 *    改用 fetch(url, { keepalive: true })，浏览器会在页面卸载后继续把请求发完，能力等价且能带凭证。
 * 3. 同一页面切后台再回来会重置计时起点，避免一次停留被重复累加。
 */

const ENDPOINT = '/api/track';

/** 低于该时长的停留视为「点进来就走」，低于1500ms的不上报，避免污染平均停留时长 */
const MIN_STAY_MS = 1500;

let sessionId = '';
let installed = false;
let enterAt = 0;
let currentPage = '';

function currentSessionId() {
  if (!sessionId) {
    sessionId = globalThis.crypto?.randomUUID?.()
      || `s-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
  }
  return sessionId;
}

function newEventId() {
  return globalThis.crypto?.randomUUID?.()
    || `e-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

/**
 * 上报一条埋点。
 * @param {string} eventType pageview / impression / click / like / favorite / share / stay
 * @param {{targetType?: string, targetId?: number|string, page?: string, durationMs?: number}} options
 * @returns {boolean} 是否已发出请求（未登录时直接忽略）
 */

//  核心上报函数
export function track(eventType, options = {}) {
  //事件类型：click/like/favorite/share/stay/pageview/impression
  if (!eventType) {
    return false;
  }
  const token = getAccessToken();
  if (!token) {
    // 未登录不上报：接口要求登录态，发出去也是 401，白跑一趟
    return false;
  }
  const body = JSON.stringify({
    eventId: newEventId(),
    eventType,  // click/like/favorite/share/stay/pageview...
    targetType: options.targetType ?? null,
    targetId: options.targetId ?? null,
    page: options.page || location.pathname,
    durationMs: options.durationMs ?? 0,
    sessionId: currentSessionId()
  });
  try {
    const request = fetch(ENDPOINT, {
      method: 'POST',
      keepalive: true, // 页面关闭也能把请求发完
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
        'X-Client-Fingerprint': getClientFingerprint()
      },
      body
    });
    // 埋点失败不能影响页面，静默吞掉
    request?.catch?.(() => {});
    return true;
  } catch {
    return false;
  }
}

function reportStay(page, durationMs) {
  if (!page || durationMs < MIN_STAY_MS) {
    return;
  }
  track('stay', { targetType: 'page', page, durationMs: Math.round(durationMs) });
}

/**
 * 安装全局埋点：路由级 pageview + 页面停留时长。
 * 在 main.js 中调用一次即可，所有页面自动获得停留统计。
 */

// 全局埋点
export function installTracker(router) {
  if (installed) {
    return;
  }
  installed = true;

  router.afterEach((to) => {
    const now = Date.now();
    if (currentPage) {
      reportStay(currentPage, now - enterAt);
    }
    currentPage = to.path;
    enterAt = now;
  });

  document.addEventListener('visibilitychange', () => {
    if (!currentPage) {
      return;
    }
    if (document.visibilityState === 'hidden') {
      reportStay(currentPage, Date.now() - enterAt);
      enterAt = 0;
    } else if (!enterAt) {
      // 从后台切回：重新计时，避免把后台时间算进停留
      enterAt = Date.now();
    }
  });

  window.addEventListener('pagehide', () => {
    if (currentPage && enterAt) {
      reportStay(currentPage, Date.now() - enterAt);
      enterAt = 0;
    }
  });

  // 结构化点击采集：业务页面只需在可点击元素上声明
  // data-track-type="knowledge" data-track-id="12"，无需逐处写 track()。
  // 用捕获阶段监听，避免被组件内部的 @click.stop 拦截。
  document.addEventListener('click', (event) => {
    const element = event.target && event.target.closest
      ? event.target.closest('[data-track-type]')
      : null;
    if (!element) {
      return;
    }
    const targetType = element.getAttribute('data-track-type');
    if (!targetType) {
      return;
    }
    const rawId = element.getAttribute('data-track-id');
    // 后端 targetId 是 Long，只上报纯数字，避免类型不匹配
    const targetId = rawId && /^\d+$/.test(rawId) ? Number(rawId) : null;
    const page = element.getAttribute('data-track-page') || currentPage || location.pathname;
    track('click', { targetType, targetId, page });
  }, true);
}
