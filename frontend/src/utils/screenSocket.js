import { getAccessToken, getClientFingerprint } from '../auth/session';

function b64url(value) {
  const bytes = new TextEncoder().encode(value || '');
  let binary = '';
  bytes.forEach((b) => { binary += String.fromCharCode(b); });
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function buildProtocol(token) {
  return `campus-diag.${b64url(token)}.${b64url(getClientFingerprint())}`;
}

export function createScreenSocket({ onSnapshot, onStatus } = {}) {
  let socket = null;
  let reconnectTimer = null;
  let heartbeatTimer = null;
  let watchdogTimer = null;
  let retries = 0;
  let stopped = false;
  let lastMessageAt = 0;

  const emit = (status) => { if (onStatus) { onStatus(status); } };

  function clearTimers() {
    if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null; }
    if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
    if (watchdogTimer) { clearInterval(watchdogTimer); watchdogTimer = null; }
  }

  function connect() {
    if (stopped) { return; }
    const token = getAccessToken();
    if (!token) {
      emit('offline');
      return;
    }
    emit(retries > 0 ? 'stale' : 'connecting');
    const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
    socket = new WebSocket(`${scheme}://${location.host}/ws/screen`, [buildProtocol(token)]);

    socket.onopen = () => {
      retries = 0;
      lastMessageAt = Date.now();
      emit('online');
      heartbeatTimer = setInterval(() => {
        if (socket?.readyState === WebSocket.OPEN) {
          socket.send('ping');
        }
      }, 15000);
      watchdogTimer = setInterval(() => {
        if (Date.now() - lastMessageAt > 20000) {
          emit('stale');
        }
      }, 5000);
    };

    socket.onmessage = (event) => {
      lastMessageAt = Date.now();
      emit('online');
      if (onSnapshot) {
        onSnapshot(event.data);
      }
    };

    socket.onerror = () => {
      emit('stale');
    };

    socket.onclose = () => {
      clearTimers();
      if (stopped) { return; }
      emit('offline');
      retries += 1;
      const delay = Math.min(30000, 1000 * (2 ** Math.min(retries, 5)));
      reconnectTimer = setTimeout(connect, delay);
    };
  }

  connect();

  return {
    close() {
      stopped = true;
      clearTimers();
      if (socket) {
        socket.close();
      }
      emit('offline');
    }
  };
}
