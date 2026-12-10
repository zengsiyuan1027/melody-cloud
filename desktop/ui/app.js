'use strict';

/* ═══════════════════════════ 基础 ═══════════════════════════ */

const $ = (sel) => document.querySelector(sel);
const el = (tag, cls, text) => {
  const n = document.createElement(tag);
  if (cls) n.className = cls;
  if (text != null) n.textContent = text;
  return n;
};

const DEFAULT_ORIGIN = atob('aHR0cHM6Ly9tdXNpYy5leGFtcGxlLmNvbQ==');

// A build made from the public repo ships the placeholder above. If an older
// build already wrote that placeholder into localStorage, ignore it: entering
// the right server once must actually take effect, not be shadowed forever by
// a dead example.com address.
function initialOrigin() {
  const fallback = DEFAULT_ORIGIN.replace(/\/+$/, '');
  const saved = (localStorage.getItem('mc.origin') || '').replace(/\/+$/, '');
  if (!saved) return fallback;
  try {
    const host = new URL(saved).hostname;
    const fallbackHost = new URL(fallback).hostname;
    if (/(^|\.)example\.com$/i.test(host) && !/(^|\.)example\.com$/i.test(fallbackHost)) {
      localStorage.removeItem('mc.origin');
      return fallback;
    }
  } catch (e) {
    return fallback;
  }
  return saved;
}

const S = {
  origin: initialOrigin(),
  token: localStorage.getItem('mc.token') || '',
  user: null,
  view: 'library',
  tracks: [],
  queue: [],
  qi: -1,
  loop: localStorage.getItem('mc.loop') || 'all',
  vol: Number(localStorage.getItem('mc.vol') || 0.8),
  q: '',
  adminTab: 'overview',
  cardPage: 1,
  cardStatus: 'all'
};

const audio = $('#audio');
const mvVideo = $('#mvVideo');

const VIDEO_EXT = new Set(['mp4', 'm4v', 'mkv', 'mov', 'webm', 'avi', 'flv',
  'wmv', 'ts', 'mpg', 'mpeg', '3gp']);

function isVideo(t) {
  if (!t) return false;
  const ext = String(t.ext || '').replace(/^\./, '').toLowerCase();
  return VIDEO_EXT.has(ext) || /^video\//i.test(t.mime || '');
}

function mvOpen() { return !$('#mvLayer').hidden; }
function mediaPaused() { return mvOpen() ? mvVideo.paused : audio.paused; }
function curMedia() { return mvOpen() ? mvVideo : audio; }

class ApiErr extends Error {
  constructor(message, status, code, data) {
    super(message);
    this.status = status;
    this.code = code;
    this.data = data || null;
  }
}

async function api(path, opts = {}) {
  const { method = 'GET', body, headers = {}, expect = 'json' } = opts;
  const h = Object.assign({}, headers);
  if (S.token) h.Authorization = 'Bearer ' + S.token;
  let payload = body;
  if (body && !(body instanceof FormData)) {
    h['Content-Type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  let res;
  try {
    res = await fetch(S.origin + path, { method, headers: h, body: payload });
  } catch (e) {
    throw new ApiErr('无法连接服务器，检查网络或地址', 0, 'network');
  }
  if (res.status === 401 && S.token) {
    signOut(true);
    throw new ApiErr('登录已失效，请重新登录', 401, 'auth');
  }
  let data = null;
  const ct = res.headers.get('content-type') || '';
  if (ct.includes('json')) {
    try { data = await res.json(); } catch (e) { data = null; }
  } else if (expect === 'text') {
    data = await res.text();
  }
  if (!res.ok) {
    throw new ApiErr((data && (data.error || data.detail)) || ('请求失败 ' + res.status),
      res.status, data && data.code, data);
  }
  return data;
}

/* ═══════════════════════════ 小工具 ═══════════════════════════ */

function esc(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => (
    { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]
  ));
}

function fmtSize(n) {
  n = Number(n) || 0;
  if (n < 1024) return n + ' B';
  const u = ['KB', 'MB', 'GB', 'TB'];
  let i = -1;
  do { n /= 1024; i++; } while (n >= 1024 && i < u.length - 1);
  const rounded = Number(n.toFixed(2));
  const text = Number.isInteger(rounded) ? String(rounded) : String(rounded);
  return text + ' ' + u[i];
}

function fmtBatch(b) {
  const m = /^B(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})/.exec(String(b || ''));
  if (!m) return String(b || '').slice(0, 16);
  return `${m[2]}-${m[3]} ${m[4]}:${m[5]}`;
}

function fmtTime(sec) {
  sec = Math.max(0, Math.floor(Number(sec) || 0));
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = sec % 60;
  const pad = (x) => String(x).padStart(2, '0');
  return h ? `${h}:${pad(m)}:${pad(s)}` : `${m}:${pad(s)}`;
}

function fmtDate(ts) {
  if (!ts) return '—';
  const d = new Date(Number(ts) * 1000);
  const p = (x) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

function stripExt(name) {
  return String(name || '').replace(/\.[^./\\]+$/, '');
}

let toastTimer = 0;
function toast(msg, isErr) {
  const t = $('#toast');
  t.textContent = msg;
  t.classList.toggle('err', !!isErr);
  t.hidden = false;
  t.style.animation = 'none';
  void t.offsetWidth;
  t.style.animation = '';
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, 2600);
}

/* ═══════════════════════════ 登录 ═══════════════════════════ */

let gateMode = 'login';

function showGate() {
  $('#boot').hidden = true;
  $('#gate').hidden = false;
  $('#shell').hidden = true;
  $('#player').hidden = true;
  $('#fServer').value = S.origin;
  $('#gateSub').textContent = gateMode === 'login' ? '登录你的私有音乐云' : '创建一个新账号';
  $('#btnLogin').textContent = gateMode === 'login' ? '登录' : '注册并登录';
  $('#btnToRegister').textContent = gateMode === 'login' ? '还没有账号？注册一个' : '已有账号？返回登录';
  $('#gateErr').textContent = '';
}

function normalizeOrigin(input) {
  let v = String(input || '').trim();
  if (!v) return '';
  if (!/^https?:\/\//i.test(v)) v = 'https://' + v;
  return v.replace(/\/+$/, '');
}

async function doGate() {
  const origin = normalizeOrigin($('#fServer').value);
  const username = $('#fUser').value.trim();
  const password = $('#fPass').value;
  const err = $('#gateErr');
  err.textContent = '';
  if (!/^https?:\/\/[^\s]+$/i.test(origin)) { err.textContent = '服务器地址不正确'; return; }
  if (!username || !password) { err.textContent = '账号和密码都要填'; return; }

  const btn = $('#btnLogin');
  btn.disabled = true;
  btn.textContent = gateMode === 'login' ? '登录中…' : '注册中…';
  try {
    S.origin = origin;
    localStorage.setItem('mc.origin', origin);
    const data = await api(gateMode === 'login' ? '/api/auth/login' : '/api/auth/register', {
      method: 'POST', body: { username, password }
    });
    S.token = data.token;
    localStorage.setItem('mc.token', S.token);
    if (window.mc) mc.setToken(S.token);
    await boot();
  } catch (e) {
    err.textContent = e.message || '登录失败';
  } finally {
    btn.disabled = false;
    btn.textContent = gateMode === 'login' ? '登录' : '注册并登录';
  }
}

function signOut(quiet) {
  if (!quiet && S.token) {
    api('/api/auth/logout', { method: 'POST' }).catch(() => {});
  }
  S.token = '';
  S.user = null;
  S.tracks = [];
  S.queue = [];
  S.qi = -1;
  localStorage.removeItem('mc.token');
  if (window.mc) mc.setToken('');
  audio.pause();
  audio.removeAttribute('src');
  closeMv();
  gateMode = 'login';
  showGate();
}

/* ═══════════════════════════ 启动 ═══════════════════════════ */

async function boot() {
  try {
    const me = await api('/api/me');
    S.user = me.user || me;
  } catch (e) {
    if (e.status === 401 || e.status === 0) { showGate(); return; }
    throw e;
  }
  $('#boot').hidden = true;
  $('#gate').hidden = true;
  $('#shell').hidden = false;
  $('#player').hidden = false;
  $('#railAdmin').hidden = !S.user.is_admin;
  $('#avatarText').textContent = (S.user.username || 'M').slice(0, 1).toUpperCase();
  await go('library');

  // Quiet check once the library is up. A self-hosted server may well be
  // offline; that must never delay or block the UI.
  setTimeout(() => checkUpdate(false), 2500);
}

async function refreshMe() {
  try {
    const me = await api('/api/me');
    S.user = me.user || me;
    $('#railAdmin').hidden = !S.user.is_admin;
  } catch (e) { /* 保持旧值 */ }
}

/* ═══════════════════════════ 路由 ═══════════════════════════ */

const VIEW_TITLE = {
  library: '曲库', favorites: '收藏', cards: '卡密', admin: '管理', settings: '设置'
};

async function go(view) {
  S.view = view;
  document.querySelectorAll('.rail-btn').forEach((b) => {
    b.classList.toggle('is-on', b.dataset.view === view);
  });
  $('#viewTitle').textContent = VIEW_TITLE[view] || 'Melody';
  $('#viewSub').textContent = '';
  const box = $('#content');
  box.innerHTML = '';

  if (view === 'library' || view === 'favorites') {
    await renderLibrary(view === 'favorites');
  } else if (view === 'cards') {
    await renderCards();
  } else if (view === 'admin') {
    await renderAdmin();
  } else if (view === 'settings') {
    renderSettings();
  }
}

/* ═══════════════════════════ 曲库 ═══════════════════════════ */

function cloudBanner(cloud) {
  if (!cloud) return null;
  if (cloud.locked) {
    const d = el('div', 'panel');
    d.style.cssText = 'border-color:rgba(242,184,181,.35);background:rgba(140,29,24,.22);margin-top:14px';
    d.innerHTML = `<h3 style="color:var(--error)">云盘已到期，且超出免费额度</h3>
      <p class="hint" style="margin-bottom:0">当前 ${fmtSize(cloud.used_bytes)} / 免费 ${fmtSize(cloud.free_bytes)}。
      只能删除文件，删到 ${fmtSize(cloud.free_bytes)} 以内才能继续上传和播放。
      ${cloud.purge_days_left > 0 ? `还剩 <b>${cloud.purge_days_left}</b> 天清理。` : ''}</p>`;
    return d;
  }
  return null;
}

async function renderLibrary(favoritesOnly) {
  const box = $('#content');
  box.innerHTML = '<div class="listhead"><div></div><div>标题</div><div>格式</div><div>大小</div><div></div></div>';
  for (let i = 0; i < 8; i++) box.appendChild(el('div', 'skeleton'));

  const qs = new URLSearchParams();
  if (S.q) qs.set('q', S.q);
  if (favoritesOnly) qs.set('favorite', '1');

  let data;
  try {
    data = await api('/api/tracks' + (qs.toString() ? '?' + qs : ''));
  } catch (e) {
    box.innerHTML = '';
    box.appendChild(emptyState('加载失败', e.message));
    return;
  }

  S.tracks = data.tracks || [];
  if (favoritesOnly) {
    $('#viewSub').textContent = `${S.tracks.length} 首收藏`;
  } else {
    const c = data.cloud;
    $('#viewSub').textContent = c
      ? `${S.tracks.length} 首 · 已用 ${fmtSize(c.used_bytes)} / ${fmtSize(c.quota_bytes)}`
      : `${S.tracks.length} 首`;
  }

  box.innerHTML = '';
  const banner = cloudBanner(data.cloud);
  if (banner) box.appendChild(banner);

  if (!S.tracks.length) {
    box.appendChild(emptyState(
      S.q ? '没有匹配的结果' : (favoritesOnly ? '还没有收藏' : '曲库是空的'),
      S.q ? `换个关键词试试。` : '点「导入文件夹」选一个目录，整个歌单会依次传上来；也可以把文件直接拖进窗口。',
      favoritesOnly ? null : 'import'
    ));
    return;
  }

  const head = el('div', 'listhead');
  head.innerHTML = '<div></div><div>标题</div><div>格式</div><div>大小</div><div></div>';
  box.appendChild(head);

  const frag = document.createDocumentFragment();
  S.tracks.forEach((t, i) => frag.appendChild(trackRow(t, i, favoritesOnly)));
  box.appendChild(frag);
}

function trackRow(t, index) {
  const row = el('div', 'row');
  row.dataset.id = t.id;
  row.dataset.index = String(index);
  const playing = S.queue[S.qi] && S.queue[S.qi].id === t.id;
  if (playing) row.classList.add('is-playing');

  const idx = el('div', 'row-idx');
  if (playing) {
    idx.innerHTML = `<div class="eq${mediaPaused() ? ' paused' : ''}"><i></i><i></i><i></i></div>`;
  } else {
    idx.innerHTML = `<span class="num">${index + 1}</span>
      <svg class="go" viewBox="0 0 24 24" width="18" height="18"><path d="M8 5.5v13l11-6.5-11-6.5Z" fill="currentColor"/></svg>`;
  }

  const main = el('div', 'row-main');
  main.innerHTML = `<div class="row-title">${esc(t.title || '未命名')}</div>
    <div class="row-sub">${esc(t.artist || '未知歌手')}${t.album ? ' · ' + esc(t.album) : ''}</div>`;

  const ext = el('div', 'row-ext');
  ext.innerHTML = `<span class="chip">${esc((t.ext || '').replace('.', ''))}</span>` +
    (t.has_subtitle ? '<span class="chip sub">CC</span>' : '');

  const size = el('div', 'row-size', fmtSize(t.size));

  const acts = el('div', 'row-acts');
  acts.innerHTML = `
    <button class="icon-btn fav${t.favorite ? ' on' : ''}" title="${t.favorite ? '取消收藏' : '收藏'}">
      <svg viewBox="0 0 24 24"><path d="M12 20s-7-4.35-7-9a4 4 0 0 1 7-2.6A4 4 0 0 1 19 11c0 4.65-7 9-7 9Z" fill="${t.favorite ? 'currentColor' : 'none'}" stroke="currentColor" stroke-width="1.9" stroke-linejoin="round"/></svg>
    </button>
    <button class="icon-btn dl" title="下载到本地">
      <svg viewBox="0 0 24 24"><path d="M12 4v11m0 0 4.2-4.2M12 15l-4.2-4.2" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/><path d="M4 17v2a1.5 1.5 0 0 0 1.5 1.5h13A1.5 1.5 0 0 0 20 19v-2" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"/></svg>
    </button>
    <button class="icon-btn del" title="删除">
      <svg viewBox="0 0 24 24"><path d="M5 7h14M9.5 7V5.2A1.2 1.2 0 0 1 10.7 4h2.6a1.2 1.2 0 0 1 1.2 1.2V7M7 7l.8 12a1.6 1.6 0 0 0 1.6 1.5h5.2a1.6 1.6 0 0 0 1.6-1.5L17 7" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/></svg>
    </button>`;

  row.append(idx, main, ext, size, acts);

  row.addEventListener('dblclick', () => playIndex(index));
  idx.addEventListener('click', () => playIndex(index));
  acts.querySelector('.fav').addEventListener('click', (e) => { e.stopPropagation(); toggleFav(t); });
  acts.querySelector('.dl').addEventListener('click', (e) => { e.stopPropagation(); downloadTrack(t); });
  acts.querySelector('.del').addEventListener('click', (e) => { e.stopPropagation(); removeTrack(t); });

  return row;
}

function emptyState(title, desc, action) {
  const box = el('div', 'empty');
  box.innerHTML = `
    <div class="ring">
      <svg viewBox="0 0 24 24" width="30" height="30"><path d="M9 18V6l10-2v12" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/><circle cx="6.5" cy="18" r="2.4" fill="none" stroke="currentColor" stroke-width="1.7"/><circle cx="16.5" cy="16" r="2.4" fill="none" stroke="currentColor" stroke-width="1.7"/></svg>
    </div>
    <h4>${esc(title)}</h4>
    <p>${esc(desc || '')}</p>`;
  if (action === 'import') {
    const b = el('button', 'btn filled', '选择文件夹导入');
    b.onclick = importFolder;
    box.appendChild(b);
  } else if (action === 'upload') {
    const b = el('button', 'btn tonal', '上传音乐');
    b.onclick = () => $('#filePick').click();
    box.appendChild(b);
  }
  return box;
}

async function toggleFav(t) {
  try {
    await api('/api/tracks/' + t.id, { method: 'PATCH', body: { favorite: !t.favorite } });
    t.favorite = !t.favorite;
    toast(t.favorite ? '已加入收藏' : '已取消收藏');
    if (S.view === 'favorites' || S.view === 'library') await renderLibrary(S.view === 'favorites');
  } catch (e) {
    toast(e.message, true);
  }
}

async function removeTrack(t) {
  if (!confirm(`删除《${t.title || '未命名'}》？\n文件会从服务器上永久移除。`)) return;
  try {
    await api('/api/tracks/' + t.id, { method: 'DELETE' });
    S.tracks = S.tracks.filter((x) => x.id !== t.id);
    if (S.queue[S.qi] && S.queue[S.qi].id === t.id) {
      audio.pause();
      closeMv();
      S.qi = -1;
      $('#npTitle').textContent = '未在播放';
      $('#npSub').textContent = '';
    }
    toast('已删除');
    await renderLibrary(S.view === 'favorites');
    refreshMe();
  } catch (e) {
    toast(e.message, true);
  }
}

function downloadTrack(t) {
  const url = S.origin + `/api/tracks/${t.id}/stream?download=1`;
  const a = document.createElement('a');
  a.href = url;
  a.download = `${t.title || 'track'}.${(t.ext || 'mp3').replace('.', '')}`;
  document.body.appendChild(a);
  a.click();
  a.remove();
  toast('开始下载…');
}

/* ═══════════════════════════ 播放器 ═══════════════════════════ */

function playIndex(index) {
  const list = S.tracks;
  if (!list[index]) return;
  S.queue = list.slice();
  S.qi = index;
  loadCurrent(true);
}

function loadCurrent(autoplay) {
  const t = S.queue[S.qi];
  if (!t) return;
  $('#npTitle').textContent = t.title || '未命名';
  $('#npSub').textContent = [t.artist, t.album].filter(Boolean).join(' · ') || '未知歌手';
  const art = $('#npArt');
  if (t.has_cover) {
    art.style.backgroundImage = `url("${S.origin}/api/tracks/${t.id}/cover")`;
    art.innerHTML = '';
  } else {
    art.style.backgroundImage = '';
    art.innerHTML = '<svg viewBox="0 0 24 24" width="24" height="24"><path d="M9 18V6l10-2v12" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/><circle cx="6.5" cy="18" r="2.4" fill="none" stroke="currentColor" stroke-width="1.7"/><circle cx="16.5" cy="16" r="2.4" fill="none" stroke="currentColor" stroke-width="1.7"/></svg>';
  }

  if (isVideo(t)) {
    // A <audio> element silently ignores the video track, which is what made
    // MVs look broken: metadata loads, nothing else happens.
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
    openMv(t, autoplay);
  } else {
    closeMv();
    audio.src = S.origin + `/api/tracks/${t.id}/stream`;
    audio.volume = S.vol;
    if (autoplay) {
      audio.play().catch(() => {
        toast('无法播放，可能云盘已到期或文件缺失', true);
      });
    }
  }
  syncRows();
}

function openMv(t, autoplay) {
  const layer = $('#mvLayer');
  layer.hidden = false;
  $('#mvTitle').textContent = [t.title || 'MV', t.artist].filter(Boolean).join(' · ');
  const note = $('#mvNote');
  note.hidden = true;
  note.textContent = '';
  mvVideo.src = S.origin + `/api/tracks/${t.id}/stream`;
  mvVideo.volume = S.vol;
  if (autoplay) {
    mvVideo.play().catch(() => {
      // mkv/avi/wmv usually carry codecs Chromium cannot decode. Say so
      // instead of leaving a black rectangle.
      note.hidden = false;
      note.textContent = '这个视频的编码当前内核解不了（常见于 mkv / avi / wmv）。点曲目右侧的下载按钮，用本地播放器打开。';
    });
  }
}

function closeMv() {
  if (!mvOpen()) return;
  mvVideo.pause();
  mvVideo.removeAttribute('src');
  mvVideo.load();
  $('#mvLayer').hidden = true;
}

function syncRows() {
  const cur = S.queue[S.qi];
  const paused = mediaPaused();
  document.querySelectorAll('.row').forEach((row) => {
    const on = cur && row.dataset.id === cur.id;
    row.classList.toggle('is-playing', !!on);
    const idx = row.querySelector('.row-idx');
    if (!idx) return;
    if (on) {
      idx.innerHTML = `<div class="eq${paused ? ' paused' : ''}"><i></i><i></i><i></i></div>`;
      const art = row.querySelector('.eq');
      if (art) art.classList.toggle('paused', paused);
    } else {
      const pos = Number(row.dataset.index || 0);
      idx.innerHTML = `<span class="num">${pos + 1}</span>
        <svg class="go" viewBox="0 0 24 24" width="18" height="18"><path d="M8 5.5v13l11-6.5-11-6.5Z" fill="currentColor"/></svg>`;
    }
  });
  $('#icoPlay').hidden = !paused;
  $('#icoPause').hidden = paused;
}

function togglePlay() {
  if (!S.queue.length) {
    if (S.tracks.length) playIndex(0);
    return;
  }
  if (mvOpen()) {
    if (mvVideo.paused) mvVideo.play().catch(() => toast('播放失败', true));
    else mvVideo.pause();
    return;
  }
  if (!audio.src) { loadCurrent(true); return; }
  if (audio.paused) audio.play().catch(() => toast('播放失败', true));
  else audio.pause();
}

function next(auto) {
  if (!S.queue.length) return;
  const m = curMedia();
  if (S.loop === 'one' && auto) { m.currentTime = 0; m.play(); return; }
  if (S.qi + 1 < S.queue.length) { S.qi++; loadCurrent(true); return; }
  if (S.loop === 'all') { S.qi = 0; loadCurrent(true); }
  else { m.pause(); m.currentTime = 0; }
}

function prev() {
  if (!S.queue.length) return;
  const m = curMedia();
  if (m.currentTime > 3) { m.currentTime = 0; return; }
  if (S.qi > 0) { S.qi--; loadCurrent(true); }
  else if (S.loop === 'all') { S.qi = S.queue.length - 1; loadCurrent(true); }
}

function bindPlayer() {
  $('#btnPlay').onclick = togglePlay;
  $('#btnNext').onclick = () => next(false);
  $('#btnPrev').onclick = prev;
  $('#mvClose').onclick = () => { closeMv(); syncRows(); };

  const timeline = (m) => {
    if (m !== curMedia() || seekDragging) return;
    const d = m.duration || 0;
    const p = d ? (m.currentTime / d) * 100 : 0;
    $('#seekFill').style.width = p + '%';
    $('#tCur').textContent = fmtTime(m.currentTime);
  };

  [audio, mvVideo].forEach((m) => {
    m.addEventListener('timeupdate', () => timeline(m));
    m.addEventListener('loadedmetadata', () => {
      if (m === curMedia()) $('#tDur').textContent = fmtTime(m.duration);
    });
    m.addEventListener('play', syncRows);
    m.addEventListener('pause', syncRows);
    m.addEventListener('ended', () => next(true));
    m.addEventListener('error', () => {
      if (!m.getAttribute('src')) return;
      if (m === mvVideo) {
        const note = $('#mvNote');
        note.hidden = false;
        note.textContent = '这个视频的编码当前内核解不了（常见于 mkv / avi / wmv）。点曲目右侧的下载按钮，用本地播放器打开。';
      } else {
        toast('播放中断：文件不可用或额度已到期', true);
      }
      syncRows();
    });
  });

  audio.addEventListener('progress', () => {
    try {
      if (audio.buffered.length && audio.duration) {
        const end = audio.buffered.end(audio.buffered.length - 1);
        $('#seekBuf').style.width = (end / audio.duration) * 100 + '%';
      }
    } catch (e) { /* ignore */ }
  });

  const seek = $('#seek');
  let seekDraggingFlag = false;
  const seekTo = (ev) => {
    const m = curMedia();
    const r = seek.getBoundingClientRect();
    const p = Math.min(1, Math.max(0, (ev.clientX - r.left) / r.width));
    $('#seekFill').style.width = p * 100 + '%';
    if (m.duration) $('#tCur').textContent = fmtTime(p * m.duration);
    return p;
  };
  seek.addEventListener('pointerdown', (ev) => {
    seekDraggingFlag = true;
    seekDragging = true;
    seek.classList.add('drag');
    seek.setPointerCapture(ev.pointerId);
    seekTo(ev);
  });
  seek.addEventListener('pointermove', (ev) => { if (seekDraggingFlag) seekTo(ev); });
  seek.addEventListener('pointerup', (ev) => {
    if (!seekDraggingFlag) return;
    const p = seekTo(ev);
    seekDraggingFlag = false;
    seekDragging = false;
    seek.classList.remove('drag');
    const m = curMedia();
    if (m.duration) m.currentTime = p * m.duration;
  });

  $('#btnLoop').onclick = () => {
    S.loop = S.loop === 'all' ? 'one' : (S.loop === 'one' ? 'off' : 'all');
    localStorage.setItem('mc.loop', S.loop);
    toast({ all: '列表循环', one: '单曲循环', off: '播完停止' }[S.loop]);
  };

  const volTrack = $('#volTrack');
  const setVol = (ev) => {
    const r = volTrack.getBoundingClientRect();
    const p = Math.min(1, Math.max(0, (ev.clientX - r.left) / r.width));
    S.vol = p;
    audio.volume = p;
    mvVideo.volume = p;
    localStorage.setItem('mc.vol', String(p));
    $('#volFill').style.width = p * 100 + '%';
  };
  let volDrag = false;
  volTrack.addEventListener('pointerdown', (ev) => { volDrag = true; setVol(ev); });
  volTrack.addEventListener('pointermove', (ev) => { if (volDrag) setVol(ev); });
  window.addEventListener('pointerup', () => { volDrag = false; });

  $('#btnMute').onclick = () => {
    const muted = !audio.muted;
    audio.muted = muted;
    mvVideo.muted = muted;
    $('#btnMute').style.opacity = muted ? '.5' : '';
  };

  audio.volume = S.vol;
  mvVideo.volume = S.vol;
  $('#volFill').style.width = S.vol * 100 + '%';

  window.addEventListener('keydown', (ev) => {
    if (ev.target.tagName === 'INPUT') return;
    if (ev.code === 'Space') { ev.preventDefault(); togglePlay(); }
    if (ev.code === 'ArrowRight' && ev.altKey) next(false);
    if (ev.code === 'ArrowLeft' && ev.altKey) prev();
  });
}

let seekDragging = false;

/* ═══════════════════════════ 上传 ═══════════════════════════ */

const uploadQueue = [];
let uploading = false;

// Matches the server's ALLOWED_EXT: anything else is rejected before a byte is
// read, so the importer and the uploader agree on what "music" means.
const MEDIA_MIME = {
  mp3: 'audio/mpeg', flac: 'audio/flac', m4a: 'audio/mp4', aac: 'audio/aac',
  ogg: 'audio/ogg', opus: 'audio/ogg', wav: 'audio/wav', ape: 'audio/x-ape',
  wv: 'audio/x-wavpack', m4b: 'audio/mp4', aiff: 'audio/aiff',
  mp4: 'video/mp4', m4v: 'video/mp4', mov: 'video/quicktime',
  mkv: 'video/x-matroska', webm: 'video/webm', avi: 'video/x-msvideo'
};

async function importFolder() {
  if (!window.mc || !mc.pickMusic) {
    toast('当前环境不支持选择文件夹', true);
    return;
  }
  const res = await mc.pickMusic();
  if (!res || res.canceled) return;
  if (!res.ok) { toast('读取文件夹失败', true); return; }

  const files = res.files || [];
  if (!files.length) {
    toast(res.skipped
      ? `这个文件夹里没有支持的格式（忽略 ${res.skipped} 个）`
      : '这个文件夹里没有音乐或视频', true);
    return;
  }

  files.forEach((f) => {
    uploadQueue.push({
      path: f.path, name: f.name, ext: f.ext, size: f.size,
      status: 'wait', pct: 0, node: null, local: true
    });
  });
  renderUploads();
  pumpUploads();

  const extra = [];
  if (res.skipped) extra.push(`忽略 ${res.skipped} 个不支持的格式`);
  if (res.tooBig) extra.push(`${res.tooBig} 个超过 512 MB`);
  if (res.truncated) extra.push('只取了前 5000 个');
  toast(`已加入 ${files.length} 个${extra.length ? '，' + extra.join('，') : ''}`);
}

// A picked path is read only when its turn comes. Reading a whole album up
// front would multiply the memory an import needs by its track count.
async function materialize(item) {
  if (item.file) return true;
  if (!item.local || !item.path || !window.mc || !mc.readMedia) return false;
  const bytes = await mc.readMedia(item.path);
  if (!bytes || !bytes.byteLength) return false;
  item.file = new File([bytes], item.name, {
    type: MEDIA_MIME[item.ext] || 'application/octet-stream'
  });
  item.path = '';
  return true;
}

function updateUpCount() {
  const c = $('#uploads').querySelector('.up-count');
  if (!c) return;
  const done = uploadQueue.filter((x) => x.status === 'done' || x.status === 'fail').length;
  c.textContent = ` ${done} / ${uploadQueue.length}`;
}

function enqueueFiles(files) {
  const list = Array.from(files).filter((f) => f.size > 0);
  if (!list.length) return;
  list.forEach((f) => {
    const item = { file: f, name: f.name, status: 'wait', pct: 0, node: null };
    uploadQueue.push(item);
  });
  renderUploads();
  pumpUploads();
}

function renderUploads() {
  const box = $('#uploads');
  if (!uploadQueue.length) { box.hidden = true; return; }
  box.hidden = false;
  box.innerHTML = '<h5>上传队列<span class="up-count"></span></h5>';
  uploadQueue.forEach((it) => {
    const d = el('div', 'up-item');
    d.innerHTML = `<div class="line"><span class="name">${esc(it.name)}</span>
      <span class="pct">${it.status === 'wait' ? '等待' : ''}</span></div>
      <div class="up-bar"><i></i></div>`;
    it.node = d;
    box.appendChild(d);
  });
  uploadQueue.forEach(paintUpload);
  updateUpCount();
}

function paintUpload(it) {
  if (!it.node) return;
  const d = it.node;
  d.classList.toggle('done', it.status === 'done');
  d.classList.toggle('fail', it.status === 'fail');
  d.querySelector('.up-bar i').style.width = (it.status === 'done' ? 100 : it.pct) + '%';
  const pct = d.querySelector('.pct');
  updateUpCount();
  pct.textContent = it.status === 'wait' ? '等待'
    : it.status === 'done' ? '完成'
    : it.status === 'fail' ? (it.error || '失败')
    : Math.round(it.pct) + '%';
}

async function pumpUploads() {
  if (uploading) return;
  const nextItem = uploadQueue.find((x) => x.status === 'wait');
  if (!nextItem) {
    if (uploadQueue.every((x) => x.status !== 'wait')) {
      const ok = uploadQueue.filter((x) => x.status === 'done').length;
      if (ok) toast(`上传完成 ${ok} 个`);
      setTimeout(() => {
        if (uploadQueue.every((x) => x.status !== 'wait')) {
          uploadQueue.length = 0;
          renderUploads();
        }
      }, 4000);
      if (S.view === 'library' || S.view === 'favorites') {
        renderLibrary(S.view === 'favorites');
      }
      refreshMe();
    }
    return;
  }
  uploading = true;
  nextItem.status = 'up';
  paintUpload(nextItem);

  if (!(await materialize(nextItem))) {
    nextItem.status = 'fail';
    nextItem.error = '读取失败';
    paintUpload(nextItem);
    uploading = false;
    pumpUploads();
    return;
  }

  const form = new FormData();
  form.append('file', nextItem.file);
  form.append('title', stripExt(nextItem.name));
  form.append('source', 'manual');

  const xhr = new XMLHttpRequest();
  xhr.open('POST', S.origin + '/api/tracks');
  xhr.setRequestHeader('Authorization', 'Bearer ' + S.token);
  xhr.upload.onprogress = (ev) => {
    if (ev.lengthComputable) {
      nextItem.pct = (ev.loaded / ev.total) * 100;
      paintUpload(nextItem);
    }
  };
  const finish = (ok, msg) => {
    nextItem.status = ok ? 'done' : 'fail';
    nextItem.pct = 100;
    if (!ok) nextItem.error = msg;
    paintUpload(nextItem);
    uploading = false;
    pumpUploads();
  };
  xhr.onload = () => {
    let data = null;
    try { data = JSON.parse(xhr.responseText); } catch (e) { /* ignore */ }
    if (xhr.status >= 200 && xhr.status < 300) {
      if (data && data.duplicate) {
        nextItem.status = 'fail';
        nextItem.error = '已在云端';
        paintUpload(nextItem);
        uploading = false;
        pumpUploads();
        return;
      }
      finish(true);
    } else {
      finish(false, (data && data.error) || ('HTTP ' + xhr.status));
    }
  };
  xhr.onerror = () => finish(false, '网络错误');
  xhr.send(form);
}

/* ═══════════════════════════ 卡密 ═══════════════════════════ */

async function renderCards() {
  const box = $('#content');
  await refreshMe();
  const u = S.user || {};
  const used = u.used_bytes || 0;
  const quota = u.quota_bytes || 1;
  const pct = Math.min(100, (used / quota) * 100);
  const expired = !!u.cloud_expired;

  $('#viewSub').textContent = `已用 ${fmtSize(used)} / ${fmtSize(quota)}`;

  box.innerHTML = `
    <div class="grid2">
      <div class="panel">
        <h3>我的容量</h3>
        <p class="hint">${expired ? '付费时长已到期，当前为免费额度。' : '兑换卡密可以叠加容量与时长。'}</p>
        <div class="quota-bar${pct > 90 ? ' warn' : ''}"><i style="width:${pct}%"></i></div>
        <div class="kv"><span>已使用</span><b>${fmtSize(used)}</b></div>
        <div class="kv"><span>总容量</span><b>${fmtSize(quota)}</b></div>
        <div class="kv"><span>剩余空间</span><b>${fmtSize(Math.max(0, quota - used))}</b></div>
        <div class="kv"><span>状态</span><b>${expired ? '已到期 · 免费 16 MB'
          : (u.cloud_days_left > 0 ? `剩余 ${u.cloud_days_left} 天`
            : (quota > 16777216 ? '永久' : '免费额度'))}</b></div>
        ${u.over_quota ? `<div class="kv" style="color:var(--error)"><span>超出免费额度</span><b>${u.purge_days_left > 0 ? u.purge_days_left + ' 天后清理' : '待清理'}</b></div>` : ''}
      </div>

      <div class="panel">
        <h3>兑换卡密</h3>
        <p class="hint">输入卡密后立即生效。容量与时长会叠加到当前账号。</p>
        <div class="inline-form" style="flex-direction:column;gap:10px">
          <input id="cardCode" placeholder="XXXX-XXXX-XXXX-XXXX" spellcheck="false" maxlength="24" style="width:100%;height:46px;flex:none">
          <button class="btn filled" id="btnRedeem" style="height:44px">兑换</button>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;margin-top:18px">
          <span class="hint" style="margin:0">没有卡密？</span>
          <button class="btn tonal" id="shopLink" style="height:34px;padding:0 14px">打开卡网</button>
        </div>
      </div>
    </div>`;

  $('#btnRedeem').onclick = redeemCard;
  $('#cardCode').addEventListener('keydown', (ev) => { if (ev.key === 'Enter') redeemCard(); });
  $('#shopLink').onclick = () => {
    if (window.mc) mc.openExternal('https://example.com/shop/melody');
  };
}

async function redeemCard() {
  const input = $('#cardCode');
  const code = String(input.value || '').trim().toUpperCase();
  if (code.length < 8) { toast('卡密格式不对', true); return; }
  const btn = $('#btnRedeem');
  btn.disabled = true;
  btn.textContent = '兑换中…';
  try {
    const blob = await encryptCard(code);
    const res = await api('/api/cards/redeem', { method: 'POST', body: { blob } });
    toast(`兑换成功，容量 ${fmtSize(res.quota_bytes || 0)}`);
    input.value = '';
    await refreshMe();
    await renderCards();
  } catch (e) {
    toast(e.message || '兑换失败', true);
  } finally {
    btn.disabled = false;
    btn.textContent = '兑换';
  }
}

function pemToArrayBuffer(pem) {
  const body = pem.replace(/-----[^-]+-----/g, '').replace(/\s+/g, '');
  const raw = atob(body);
  const buf = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) buf[i] = raw.charCodeAt(i);
  return buf.buffer;
}

async function encryptCard(code) {
  const pk = await api('/api/app/pubkey');
  const key = await crypto.subtle.importKey(
    'spki', pemToArrayBuffer(pk.key),
    { name: 'RSA-OAEP', hash: 'SHA-256' }, false, ['encrypt']
  );
  const nonce = Math.random().toString(36).slice(2, 10);
  const plain = `${code.replace(/-/g, '')}|${Math.floor(Date.now() / 1000)}|${nonce}`;
  const enc = await crypto.subtle.encrypt(
    { name: 'RSA-OAEP' }, key, new TextEncoder().encode(plain)
  );
  return btoa(String.fromCharCode.apply(null, new Uint8Array(enc)));
}

/* ═══════════════════════════ 管理 ═══════════════════════════ */

async function renderAdmin() {
  const box = $('#content');
  box.innerHTML = `
    <div class="tabs">
      <button class="tab${S.adminTab === 'overview' ? ' is-on' : ''}" data-tab="overview">概览</button>
      <button class="tab${S.adminTab === 'cards' ? ' is-on' : ''}" data-tab="cards">卡密</button>
    </div>
    <div id="adminBody"></div>`;
  box.querySelectorAll('.tab').forEach((b) => {
    b.onclick = () => { S.adminTab = b.dataset.tab; renderAdmin(); };
  });

  if (S.adminTab === 'overview') await renderOverview();
  else await renderCardTable();
}

async function renderOverview() {
  const body = $('#adminBody');
  body.innerHTML = '<div class="skeleton" style="height:120px"></div>';
  let d;
  try {
    d = await api('/api/admin/overview');
  } catch (e) {
    body.innerHTML = '';
    body.appendChild(emptyState('读取失败', e.message));
    return;
  }
  const tile = (label, value, sub) => `
    <div class="panel" style="padding:18px 20px">
      <div style="font-size:12.5px;color:var(--on-surface-dim)">${label}</div>
      <div style="font-size:26px;font-weight:600;margin-top:6px;letter-spacing:.3px">${value}</div>
      <div style="font-size:12px;color:var(--on-surface-dim);margin-top:4px">${sub || ''}</div>
    </div>`;
  body.innerHTML = `<div style="display:grid;grid-template-columns:repeat(3,1fr);gap:14px;margin-top:6px">
      ${tile('用户', d.users + (d.users_max ? ' / ' + d.users_max : ''), '注册模式 ' + d.register_mode)}
      ${tile('曲目', d.tracks, '文件共 ' + fmtSize(d.bytes_files))}
      ${tile('磁盘剩余', fmtSize(d.disk_free), '账号占用 ' + fmtSize(d.bytes_used))}
    </div>
    <div class="panel" style="margin-top:16px">
      <h3>运行状态</h3>
      <div class="kv"><span>在线会话</span><b>${d.sessions}</b></div>
      <div class="kv"><span>新账号默认容量</span><b>${fmtSize(d.quota_default)}</b></div>
    </div>`;
}

async function renderCardTable() {
  const body = $('#adminBody');
  body.innerHTML = `
    <div class="panel" style="margin-bottom:16px">
      <h3>生成卡密</h3>
      <p class="hint">容量与时长都从兑换时开始计时。</p>
      <div style="display:grid;grid-template-columns:repeat(4,1fr) auto;gap:10px;align-items:end">
        <label class="field" style="margin:0"><span>数量</span><input id="gCount" type="number" min="1" max="200" value="10"></label>
        <label class="field" style="margin:0"><span>容量 (MB)</span><input id="gMb" type="number" min="16" value="1024"></label>
        <label class="field" style="margin:0"><span>天数</span><input id="gDays" type="number" min="1" value="30"></label>
        <label class="field" style="margin:0"><span>方式</span>
          <select id="gMode" style="width:100%;height:44px;padding:0 12px;border-radius:10px;border:1px solid var(--outline-v);background:var(--container);color:inherit">
            <option value="add">叠加</option><option value="set">覆盖</option>
          </select>
        </label>
        <button class="btn filled" id="btnGen" style="height:44px">生成</button>
      </div>
    </div>

    <div class="panel">
      <div style="display:flex;align-items:center;gap:10px;margin-bottom:12px">
        <h3 style="margin:0">卡密列表</h3>
        <select id="cStatus" style="height:34px;padding:0 10px;border-radius:8px;border:1px solid var(--outline-v);background:var(--container);color:inherit;font-size:12.5px">
          <option value="all">全部</option><option value="unused">未使用</option>
          <option value="used">已使用</option><option value="revoked">已销毁</option>
        </select>
        <span id="cCount" style="font-size:12.5px;color:var(--on-surface-dim)"></span>
      </div>
      <div id="cardList"><div class="skeleton" style="height:160px"></div></div>
      <div class="pager">
        <button class="btn text" id="pgPrev">上一页</button>
        <span class="page" id="pgInfo"></span>
        <button class="btn text" id="pgNext">下一页</button>
      </div>
    </div>`;

  $('#cStatus').value = S.cardStatus;
  $('#cStatus').onchange = () => { S.cardStatus = $('#cStatus').value; S.cardPage = 1; loadCards(); };
  $('#btnGen').onclick = generateCards;
  $('#pgPrev').onclick = () => { if (S.cardPage > 1) { S.cardPage--; loadCards(); } };
  $('#pgNext').onclick = () => { S.cardPage++; loadCards(); };
  await loadCards();
}

async function loadCards() {
  const box = $('#cardList');
  if (!box) return;
  box.innerHTML = '<div class="skeleton" style="height:160px"></div>';
  let d;
  try {
    d = await api(`/api/admin/cards?status=${S.cardStatus}&page=${S.cardPage}&size=20`);
  } catch (e) {
    box.innerHTML = '';
    box.appendChild(emptyState('读取失败', e.message));
    return;
  }
  const items = d.items || [];
  $('#cCount').textContent = `共 ${d.total || 0} 张`;
  const pages = Math.max(1, Math.ceil((d.total || 0) / 20));
  $('#pgInfo').textContent = `${S.cardPage} / ${pages}`;
  $('#pgNext').disabled = S.cardPage >= pages;
  $('#pgPrev').disabled = S.cardPage <= 1;

  if (!items.length) {
    box.innerHTML = '';
    box.appendChild(emptyState('没有卡密', '换个筛选条件，或先生成一批。'));
    return;
  }

  const STATE = {
    unused: ['未使用', 'var(--primary)'],
    used: ['已使用', 'var(--tertiary)'],
    expired: ['已过期', 'var(--on-surface-dim)'],
    revoked: ['已销毁', 'var(--on-surface-dim)']
  };

  const rows = items.map((c) => {
    const st = STATE[c.status] || (c.revoked ? STATE.revoked : STATE.unused);
    const usedBy = c.used_by ? ` <span class="muted" style="font-size:11.5px">${esc(c.used_by)}</span>` : '';
    return `<tr data-code="${esc(c.raw_code || c.code)}">
      <td><code>${esc(c.code)}</code>${usedBy}</td>
      <td>${fmtSize(c.quota_bytes)}</td>
      <td class="muted">${c.valid_days ? '激活后 ' + c.valid_days + ' 天' : '永久'}</td>
      <td style="color:${st[1]}">${st[0]}</td>
      <td class="muted">${esc(fmtBatch(c.batch_id))}</td>
      <td style="text-align:right">${c.revoked ? '' : '<button class="btn text danger-x" style="height:30px;padding:0 12px;color:var(--error)">销毁</button>'}</td>
    </tr>`;
  }).join('');

  box.innerHTML = `<table class="table">
    <thead><tr><th>卡密</th><th>容量</th><th>时长</th><th>状态</th><th>批次</th><th></th></tr></thead>
    <tbody>${rows}</tbody></table>`;

  box.querySelectorAll('.danger-x').forEach((b) => {
    b.onclick = async () => {
      const code = b.closest('tr').dataset.code;
      if (!confirm('销毁这张卡密？销毁后无法恢复。')) return;
      try {
        await api('/api/admin/cards/bulk', { method: 'POST', body: { action: 'destroy', codes: [code] } });
        toast('已销毁');
        await loadCards();
      } catch (e) { toast(e.message, true); }
    };
  });
}

async function generateCards() {
  const count = Number($('#gCount').value) || 0;
  const mb = Number($('#gMb').value) || 0;
  const days = Number($('#gDays').value) || 0;
  const mode = $('#gMode').value;
  if (count < 1 || count > 200) { toast('数量 1-200', true); return; }
  if (mb < 16) { toast('容量至少 16 MB', true); return; }
  const btn = $('#btnGen');
  btn.disabled = true;
  try {
    const r = await api('/api/admin/cards', {
      method: 'POST', body: { count, quota_mb: mb, valid_days: days, mode }
    });
    const codes = (r.codes || []).join('\n');
    if (codes && navigator.clipboard) {
      try { await navigator.clipboard.writeText(codes); } catch (e) { /* ignore */ }
    }
    toast(`已生成 ${r.codes ? r.codes.length : count} 张，已复制到剪贴板`);
    S.cardPage = 1;
    S.cardStatus = 'unused';
    $('#cStatus').value = 'unused';
    await loadCards();
  } catch (e) {
    toast(e.message, true);
  } finally {
    btn.disabled = false;
  }
}

/* ═══════════════════════════ 更新 ═══════════════════════════ */

const U = { latest: null, busy: false };

function updHint(text, bad) {
  const node = $('#updHint');
  if (!node) return;
  node.textContent = text;
  node.style.color = bad ? 'var(--error)' : '';
}

async function checkUpdate(manual) {
  if (!window.mc || !mc.checkUpdate) {
    if (manual) toast('当前环境不支持检查更新', true);
    return;
  }
  if (manual) updHint('正在检查…');
  const res = await mc.checkUpdate(S.origin);
  if (!res.ok) {
    if (manual) updHint('检查失败：' + (res.error || '网络不可用'), true);
    return;
  }
  if (!res.update) {
    U.latest = null;
    S.appVersion = res.current || S.appVersion;
    $('#btnUpdate').hidden = true;
    if (manual) updHint('已是最新版本 ' + res.current);
    return;
  }
  U.latest = res.latest;
  S.appVersion = res.current || S.appVersion;
  $('#btnUpdate').hidden = false;
  $('#btnUpdate').title = '新版本 ' + res.latest.version_name;
  if (manual) {
    updHint('');
    openUpdate();
  }
}

function openUpdate() {
  const l = U.latest;
  if (!l) return;
  $('#updTitle').textContent = '新版本 ' + l.version_name;
  $('#updSub').textContent = '当前 ' + (S.appVersion || '')
    + ' · ' + fmtSize(l.size)
    + (l.mandatory ? ' · 建议尽快更新' : '');
  $('#updNotes').textContent = l.notes || '这个版本没有写更新说明。';
  $('#updStatus').textContent = '下载后会打开安装向导，按提示下一步即可，账号和缓存都会保留。';
  $('#updStatus').className = 'upd-status';
  $('#updBarWrap').hidden = true;
  $('#updBar').style.width = '0%';
  $('#updGo').disabled = false;
  $('#updGo').textContent = '下载并安装';
  $('#updMask').hidden = false;
}

function closeUpdate() {
  if (U.busy) return;
  $('#updMask').hidden = true;
}

async function runUpdate() {
  if (U.busy || !U.latest) return;
  U.busy = true;
  const btn = $('#updGo');
  const l = U.latest;
  btn.disabled = true;
  btn.textContent = '下载中…';
  $('#updBarWrap').hidden = false;
  $('#updBar').style.width = '0%';
  $('#updStatus').className = 'upd-status';
  $('#updStatus').textContent = '正在下载安装包…';

  const res = await mc.downloadUpdate(S.origin, {
    version_name: l.version_name,
    download_url: l.download_url,
    size: l.size,
    sha256: l.sha256
  });

  if (!res.ok) {
    U.busy = false;
    $('#updStatus').textContent = '下载失败：' + (res.error || '未知错误');
    $('#updStatus').className = 'upd-status bad';
    btn.disabled = false;
    btn.textContent = '重试';
    return;
  }

  $('#updBar').style.width = '100%';
  $('#updStatus').textContent = '校验通过，正在打开安装向导…';
  btn.textContent = '正在安装…';
  const inst = await mc.installUpdate(res.path);
  if (inst && inst.ok === false) {
    U.busy = false;
    $('#updStatus').textContent = '安装包已下载到 ' + res.path + '，请手动双击运行。';
    $('#updStatus').className = 'upd-status bad';
    btn.disabled = false;
    btn.textContent = '重新下载';
  }
}

if (window.mc && mc.onUpdateProgress) {
  mc.onUpdateProgress((p) => {
    const bar = $('#updBar');
    if (!bar) return;
    bar.style.width = (p.percent || 0) + '%';
    const st = $('#updStatus');
    if (!st) return;
    const speed = p.speed > 0 ? ' · ' + fmtSize(p.speed) + '/s' : '';
    st.textContent = p.total
      ? `正在下载… ${fmtSize(p.received)} / ${fmtSize(p.total)}（${p.percent}%）${speed}`
      : `正在下载… ${fmtSize(p.received)}${speed}`;
  });
}

/* ═══════════════════════════ 设置 ═══════════════════════════ */

function renderSettings() {
  const box = $('#content');
  const u = S.user || {};
  box.innerHTML = `
    <div class="grid2">
      <div class="panel">
        <h3>账号</h3>
        <p class="hint">当前登录的账号与服务器。</p>
        <div class="kv"><span>用户名</span><b>${esc(u.username || '')}</b></div>
        <div class="kv"><span>服务器</span><b style="font-family:ui-monospace,Consolas,monospace;font-size:12.5px">${esc(S.origin)}</b></div>
        <div class="kv"><span>注册时间</span><b>${fmtDate(u.created_at)}</b></div>
        <div class="kv"><span>角色</span><b>${u.is_admin ? '管理员' : '普通用户'}</b></div>
        <div style="margin-top:16px"><button class="btn danger" id="btnOut">退出登录</button></div>
      </div>

      <div class="panel">
        <h3>关于</h3>
        <p class="hint">Melody 桌面客户端</p>
        <div class="kv"><span>客户端版本</span><b id="appVer">—</b></div>
        <div class="kv"><span>内核</span><b id="appCore">—</b></div>
        <div class="kv"><span>缓存目录</span><b style="font-size:12px;color:var(--on-surface-dim)">%APPDATA%\\Melody</b></div>
        <div style="margin-top:16px;display:flex;align-items:center;gap:12px">
          <button class="btn tonal" id="btnCheckUpd">检查更新</button>
          <span class="hint" id="updHint" style="margin:0"></span>
        </div>
        <p class="hint" style="margin-top:16px;margin-bottom:0">
          退出登录不会删除本地缓存的账号密码，下次打开可直接登录。安装新版本会覆盖程序文件，账号与缓存保留。
        </p>
        <p class="hint" style="margin-top:8px;margin-bottom:0">
          关闭窗口不会退出程序，会留在系统托盘，上传和播放继续；右键托盘图标选「退出 Melody」才真正结束。
        </p>
      </div>
    </div>`;

  $('#btnOut').onclick = () => {
    if (confirm('退出当前账号？')) signOut(false);
  };
  $('#btnCheckUpd').onclick = () => checkUpdate(true);
  if (window.mc && mc.info) {
    mc.info().then((i) => {
      S.appVersion = i.version;
      $('#appVer').textContent = i.version;
      $('#appCore').textContent = `Electron ${i.electron} · Chromium ${i.chrome}`;
    });
  }
}

/* ═══════════════════════════ 事件绑定 ═══════════════════════════ */

function bindGlobal() {
  document.querySelectorAll('.rail-btn').forEach((b) => {
    b.onclick = () => go(b.dataset.view);
  });
  $('#railAvatar').onclick = () => go('settings');

  let qTimer = 0;
  $('#q').addEventListener('input', (e) => {
    S.q = e.target.value.trim();
    $('#qClear').hidden = !S.q;
    clearTimeout(qTimer);
    qTimer = setTimeout(() => {
      if (S.view === 'library' || S.view === 'favorites') renderLibrary(S.view === 'favorites');
      else go('library');
    }, 260);
  });
  $('#qClear').onclick = () => {
    $('#q').value = '';
    S.q = '';
    $('#qClear').hidden = true;
    renderLibrary(false);
  };

  $('#btnUpload').onclick = () => $('#filePick').click();
  $('#btnImport').onclick = importFolder;
  $('#filePick').onchange = (e) => {
    enqueueFiles(e.target.files);
    e.target.value = '';
  };

  $('#btnLogin').onclick = doGate;
  $('#fPass').addEventListener('keydown', (e) => { if (e.key === 'Enter') doGate(); });
  $('#btnToRegister').onclick = () => {
    gateMode = gateMode === 'login' ? 'register' : 'login';
    showGate();
  };

  // 拖拽上传
  ['dragover', 'drop'].forEach((t) => {
    window.addEventListener(t, (e) => e.preventDefault());
  });
  window.addEventListener('drop', (e) => {
    if (!S.token) return;
    if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length) {
      enqueueFiles(e.dataTransfer.files);
    }
  });

  $('#btnUpdate').onclick = openUpdate;
  $('#updClose').onclick = closeUpdate;
  $('#updLater').onclick = closeUpdate;
  $('#updGo').onclick = runUpdate;

  bindPlayer();
}

/* ═══════════════════════════ 入口 ═══════════════════════════ */

(async function main() {
  if (window.mc) {
    mc.setToken(S.token);
    if (mc.info) mc.info().then((i) => { S.appVersion = i.version; }).catch(() => {});
  }
  bindGlobal();
  if (window.mc && mc.onCheckUpdate) mc.onCheckUpdate(() => checkUpdate(true));
  $('#gateVer').textContent = 'Melody Desktop · ' + (navigator.userAgent.includes('Electron') ? 'Electron' : 'Web');

  if (S.token) {
    try {
      await boot();
      return;
    } catch (e) {
      // 回落到登录页
    }
  }
  showGate();
})();
