export function requestScreenFullscreen(el) {
  if (!el) { return; }
  if (document.fullscreenElement) {
    document.exitFullscreen?.();
  } else {
    el.requestFullscreen?.();
  }
}

function fit(el) {
  if (!el) { return; }
  if (!document.fullscreenElement) {
    el.style.transform = '';
    el.style.width = '';
    el.style.height = '';
    return;
  }
  const scale = Math.min(window.innerWidth / 1920, window.innerHeight / 1080);
  el.style.width = '1920px';
  el.style.height = '1080px';
  el.style.transformOrigin = 'top left';
  el.style.transform = `scale(${scale})`;
}

export function bindScreenFit(el) {
  if (!el) { return () => {}; }
  const handler = () => fit(el);
  window.addEventListener('resize', handler);
  document.addEventListener('fullscreenchange', handler);
  fit(el);
  return () => {
    window.removeEventListener('resize', handler);
    document.removeEventListener('fullscreenchange', handler);
    el.style.transform = '';
    el.style.width = '';
    el.style.height = '';
  };
}
