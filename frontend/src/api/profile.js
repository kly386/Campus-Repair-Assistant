import http from './http';

/** 我的实时画像（优先返回内存实时特征） */
export function getMyProfile() {
  return http.get('/profile/me').then((resp) => resp.data?.data || {});
}

/** 我最近 20 条埋点明细，用于自查采集是否正确 */
export function getMyEvents() {
  return http.get('/profile/events').then((resp) => resp.data?.data || []);
}

/** 画像驱动的推荐列表（可解释规则打分） */
export function getRecommended() {
  return http.get('/profile/recommend').then((resp) => resp.data?.data || []);
}

/** 当前用户的交互图（用户-页面-资源） */
export function getInteractionGraph(days = 30) {
  return http
    .get('/profile/graph', { params: { days } })
    .then((resp) => resp.data?.data || { nodes: [], edges: [], topTargets: [] });
}
