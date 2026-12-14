import http from './http';

/** 我的实时画像（优先返回内存实时特征） */
export function getMyProfile() {
  return http.get('/profile/me').then((resp) => resp.data?.data || {});
}

/** 我最近 20 条埋点明细，用于自查采集是否正确 */
export function getMyEvents() {
  return http.get('/profile/events').then((resp) => resp.data?.data || []);
}

/** 画像驱动的推荐列表（已审核知识条目召回） */
export function getRecommended() {
  return http.get('/profile/recommend').then((resp) => resp.data?.data || []);
}
