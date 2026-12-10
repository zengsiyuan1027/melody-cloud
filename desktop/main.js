'use strict';

const { app, BrowserWindow, ipcMain, session, shell, Menu, Tray,
  nativeImage, Notification, dialog } = require('electron');
const path = require('path');
const fs = require('fs');
const crypto = require('crypto');
const http = require('http');
const https = require('https');
const { spawn } = require('child_process');
const { URL } = require('url');

let win = null;
let tray = null;
let quitting = false;
let closeHinted = false;
let authToken = '';

// Pin the profile directory instead of deriving it from package.json's name:
// renaming the app must not orphan a user's saved server address and token,
// and the installer/uninstaller docs both point at %APPDATA%\Melody.
app.setPath('userData', path.join(app.getPath('appData'), 'Melody'));

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  // Launching the shortcut again must bring the tray-resident window back,
  // not just focus something that is hidden.
  app.on('second-instance', () => {
    showWindow();
  });
}

function applyAuth() {
  // Every request the renderer makes to the media server carries the session
  // token. This is what lets a plain <audio src> and an <a download> work
  // without the page having to fetch megabytes into memory first.
  session.defaultSession.webRequest.onBeforeSendHeaders((details, callback) => {
    const headers = details.requestHeaders;
    if (authToken && /^https?:/i.test(details.url) && !headers.Authorization) {
      headers.Authorization = 'Bearer ' + authToken;
    }
    callback({ requestHeaders: headers });
  });
}

function createWindow() {
  win = new BrowserWindow({
    width: 1200,
    height: 780,
    minWidth: 980,
    minHeight: 640,
    backgroundColor: '#131218',
    title: 'Melody',
    icon: path.join(__dirname, 'ui', 'icon.png'),
    show: false,
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      spellcheck: false
    }
  });

  Menu.setApplicationMenu(null);
  win.loadFile(path.join(__dirname, 'ui', 'index.html'));
  win.once('ready-to-show', () => win.show());

  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:/i.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });

  win.on('closed', () => { win = null; });

  // Closing the window is not quitting: uploads, downloads and playback keep
  // running, and the tray icon is the way back. Without a tray (some Linux
  // sessions) fall back to the old behaviour rather than trapping the app.
  win.on('close', (event) => {
    if (quitting || !tray) return;
    event.preventDefault();
    win.hide();
    if (!closeHinted) {
      closeHinted = true;
      const note = new Notification({
        title: 'Melody 仍在后台运行',
        body: '窗口已收进托盘，上传不会中断。右键托盘图标可以退出。'
      });
      try { note.show(); } catch (e) { /* notifications unavailable */ }
    }
  });
}

function showWindow() {
  if (!win) { createWindow(); return; }
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

function createTray() {
  try {
    const iconPath = path.join(__dirname, 'ui',
      process.platform === 'win32' ? 'icon.ico' : 'icon.png');
    let img = nativeImage.createFromPath(iconPath);
    if (process.platform !== 'win32' && !img.isEmpty()) {
      img = img.resize({ width: 22, height: 22 });
    }
    tray = new Tray(img);
    tray.setToolTip('Melody');
    tray.setContextMenu(Menu.buildFromTemplate([
      { label: '打开主窗口', click: showWindow },
      { label: '检查更新', click: () => {
          showWindow();
          if (win) win.webContents.send('mc:check-update');
        } },
      { type: 'separator' },
      { label: '退出 Melody', click: () => { quitting = true; app.quit(); } }
    ]));
    tray.on('double-click', showWindow);
    tray.on('click', showWindow);
    return true;
  } catch (e) {
    // Headless or tray-less desktops: leave the window with normal close.
    tray = null;
    return false;
  }
}

ipcMain.on('mc:token', (event, token) => {
  authToken = typeof token === 'string' ? token : '';
});

ipcMain.on('mc:open-external', (event, url) => {
  if (typeof url === 'string' && /^https?:/i.test(url)) shell.openExternal(url);
});

ipcMain.handle('mc:save-blob', async (event, name, base64) => {
  const safe = String(name || 'track').replace(/[\\/:*?"<>|]/g, '_');
  const { canceled, filePath } = await dialog.showSaveDialog(win, { defaultPath: safe });
  if (canceled || !filePath) return { ok: false };
  fs.writeFileSync(filePath, Buffer.from(base64, 'base64'));
  return { ok: true, path: filePath };
});

/* ─────────────────────── 本地音乐导入 ───────────────────────
 *
 * The renderer never sees the filesystem. It asks for a folder, gets a list of
 * media files, and then reads them one by one through a whitelist built during
 * that scan. A path the user did not pick is refused, so this cannot be turned
 * into a "read any file" gadget.
 */

const MEDIA_EXT = new Set(['mp3', 'flac', 'm4a', 'aac', 'ogg', 'opus', 'wav',
  'ape', 'wv', 'm4b', 'aiff', 'mp4', 'm4v', 'mov', 'mkv', 'webm', 'avi']);
const MAX_IMPORT_FILE = 512 * 1024 * 1024;
const MAX_IMPORT_FILES = 5000;
const pickedFiles = new Set();
let lastMusicRoot = '';

async function walkMusic(dir, out, depth, stats) {
  if (depth > 8 || out.length >= MAX_IMPORT_FILES) return;
  let entries;
  try {
    entries = await fs.promises.readdir(dir, { withFileTypes: true });
  } catch (e) {
    return;
  }
  for (const entry of entries) {
    if (out.length >= MAX_IMPORT_FILES) return;
    if (entry.name.startsWith('.') || entry.name === 'node_modules') continue;
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      await walkMusic(full, out, depth + 1, stats);
      continue;
    }
    if (!entry.isFile()) continue;
    const ext = path.extname(entry.name).slice(1).toLowerCase();
    if (!MEDIA_EXT.has(ext)) { stats.skipped += 1; continue; }
    let st;
    try { st = await fs.promises.stat(full); } catch (e) { continue; }
    if (!st.size) continue;
    if (st.size > MAX_IMPORT_FILE) { stats.tooBig += 1; continue; }
    out.push({ path: full, name: entry.name, ext, size: st.size });
    pickedFiles.add(full);
  }
}

ipcMain.handle('mc:pick-music', async () => {
  const opts = {
    title: '选择音乐文件夹',
    buttonLabel: '导入这个文件夹',
    properties: ['openDirectory']
  };
  if (lastMusicRoot) opts.defaultPath = lastMusicRoot;
  const { canceled, filePaths } = await dialog.showOpenDialog(win, opts);
  if (canceled || !filePaths.length) return { ok: false, canceled: true };
  lastMusicRoot = filePaths[0];
  const files = [];
  const stats = { skipped: 0, tooBig: 0 };
  await walkMusic(lastMusicRoot, files, 0, stats);
  return {
    ok: true,
    root: lastMusicRoot,
    files,
    skipped: stats.skipped,
    tooBig: stats.tooBig,
    truncated: files.length >= MAX_IMPORT_FILES
  };
});

ipcMain.handle('mc:read-media', async (event, file) => {
  if (typeof file !== 'string' || !pickedFiles.has(file)) return null;
  try {
    const st = await fs.promises.stat(file);
    if (!st.size || st.size > MAX_IMPORT_FILE) return null;
    return await fs.promises.readFile(file);
  } catch (e) {
    return null;
  }
});

/* ─────────────────────────── 更新 ─────────────────────────── */

// The server keeps the Windows build on its own version line, so 1.0.1 here
// has no relation to the APK's version code. It compares integers, hence the
// mapping: major*10000 + minor*100 + patch. Keep it stable — changing it
// would make every installed client think the current build is ancient.
function versionCode(version) {
  const parts = String(version || '0.0.0').split('.');
  const at = (i) => parseInt(parts[i], 10) || 0;
  return at(0) * 10000 + at(1) * 100 + at(2);
}

function httpGet(url, onProgress) {
  return new Promise((resolve, reject) => {
    const mod = /^https:/i.test(url) ? https : http;
    const req = mod.get(url, {
      timeout: 30000,
      headers: { 'User-Agent': 'Melody-Desktop/' + app.getVersion() }
    }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume();
        // The server answers /latest with a 302; follow it once.
        resolve(httpGet(new URL(res.headers.location, url).toString(), onProgress));
        return;
      }
      if (res.statusCode !== 200) {
        res.resume();
        reject(new Error('HTTP ' + res.statusCode));
        return;
      }
      const total = parseInt(res.headers['content-length'] || '0', 10);
      const chunks = [];
      let received = 0;
      res.on('data', (chunk) => {
        chunks.push(chunk);
        received += chunk.length;
        if (onProgress) onProgress(received, total);
      });
      res.on('end', () => resolve(Buffer.concat(chunks)));
      res.on('error', reject);
    });
    req.on('timeout', () => req.destroy(new Error('timeout')));
    req.on('error', reject);
  });
}

function originOf(value) {
  if (typeof value !== 'string') return '';
  const trimmed = value.trim().replace(/\/+$/, '');
  return /^https?:\/\/[^\s/]+/i.test(trimmed) ? trimmed : '';
}

// Streams the installer to disk while hashing it. Buffering a 65 MB setup in
// memory works, but it doubles on the way out and leaves no partial file to
// resume from; on a slow uplink the old version also looked frozen.
function downloadTo(url, dest, onProgress, depth) {
  depth = depth || 0;
  return new Promise((resolve, reject) => {
    const mod = /^https:/i.test(url) ? https : http;
    const req = mod.get(url, {
      timeout: 60000,
      headers: { 'User-Agent': 'Melody-Desktop/' + app.getVersion() }
    }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume();
        if (depth >= 3) { reject(new Error('too many redirects')); return; }
        resolve(downloadTo(new URL(res.headers.location, url).toString(),
          dest, onProgress, depth + 1));
        return;
      }
      if (res.statusCode !== 200) {
        res.resume();
        reject(new Error('HTTP ' + res.statusCode));
        return;
      }
      const total = parseInt(res.headers['content-length'] || '0', 10);
      const hash = crypto.createHash('sha256');
      const out = fs.createWriteStream(dest);
      let received = 0;
      let mark = Date.now();
      let markBytes = 0;
      let speed = 0;
      let done = false;
      const fail = (err) => {
        if (done) return;
        done = true;
        out.destroy();
        try { fs.unlinkSync(dest); } catch (_) {}
        reject(err);
      };
      res.on('data', (chunk) => {
        received += chunk.length;
        hash.update(chunk);
        const now = Date.now();
        if (now - mark >= 500) {
          speed = Math.round((received - markBytes) * 1000 / (now - mark));
          mark = now;
          markBytes = received;
          if (onProgress) onProgress(received, total, speed);
        }
      });
      res.on('error', fail);
      out.on('error', fail);
      out.on('finish', () => {
        if (done) return;
        done = true;
        if (onProgress) onProgress(received, total, speed);
        resolve({ size: received, sha256: hash.digest('hex'), total });
      });
      res.pipe(out);
    });
    req.on('timeout', () => req.destroy(new Error('timeout')));
    req.on('error', reject);
  });
}

// Set only after a download that passed the size and hash checks. Running an
// arbitrary path handed over by the renderer would turn this into a launcher.
let pendingInstaller = '';

ipcMain.handle('mc:update-check', async (event, origin) => {
  const base = originOf(origin);
  if (!base) return { ok: false, error: 'bad-origin' };
  const current = app.getVersion();
  const code = versionCode(current);
  try {
    const body = await httpGet(base + '/api/desktop/update?version_code=' + code);
    const data = JSON.parse(body.toString('utf8'));
    return {
      ok: true,
      current,
      current_code: code,
      update: !!data.update && !!data.latest,
      latest: data.latest || null
    };
  } catch (e) {
    // Offline is the normal case for a self-hosted server; stay quiet.
    return { ok: false, error: String((e && e.message) || e) };
  }
});

ipcMain.handle('mc:update-download', async (event, origin, latest) => {
  const base = originOf(origin);
  if (!base || !latest || !latest.download_url || !latest.version_name) {
    return { ok: false, error: 'bad-request' };
  }
  if (!/^[0-9A-Za-z._-]+$/.test(latest.version_name)) {
    return { ok: false, error: 'bad-version' };
  }
  const target = path.join(app.getPath('temp'),
    'Melody-Setup-' + latest.version_name + '.exe');
  const part = target + '.part';
  try {
    const got = await downloadTo(base + latest.download_url, part, (received, total, speed) => {
      if (win && !win.isDestroyed()) {
        win.webContents.send('mc:update-progress', {
          received,
          total,
          speed: speed || 0,
          percent: total > 0 ? Math.round(received * 1000 / total) / 10 : 0
        });
      }
    });
    if (latest.size && got.size !== latest.size) {
      throw new Error('安装包大小不符');
    }
    if (latest.sha256 && got.sha256.toLowerCase() !== String(latest.sha256).toLowerCase()) {
      throw new Error('安装包校验失败');
    }
    fs.renameSync(part, target);
    pendingInstaller = target;
    return { ok: true, path: target, size: got.size };
  } catch (e) {
    try { fs.unlinkSync(part); } catch (_) {}
    return { ok: false, error: String((e && e.message) || e) };
  }
});

ipcMain.handle('mc:update-install', (event, file) => new Promise((resolve) => {
  if (!pendingInstaller || file !== pendingInstaller || !fs.existsSync(file)) {
    resolve({ ok: false, error: 'missing' });
    return;
  }
  // Hand over to the NSIS wizard and step aside: it kills the running exe
  // before replacing files, and relaunches the app from its finish page.
  const child = spawn(file, [], { detached: true, stdio: 'ignore' });
  let settled = false;
  child.on('spawn', () => {
    settled = true;
    child.unref();
    setTimeout(() => app.quit(), 800);
    resolve({ ok: true });
  });
  child.on('error', () => {
    if (settled) return;
    // Do not quit on a failed launch: the user would lose the window and be
    // left with an installer they cannot find. Keep the app open instead.
    resolve({ ok: false, error: '无法启动安装程序' });
  });
}));

ipcMain.handle('mc:app-info', () => ({
  version: app.getVersion(),
  electron: process.versions.electron,
  chrome: process.versions.chrome,
  platform: process.platform
}));

app.whenReady().then(() => {
  applyAuth();
  createTray();
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

// Reaching here with a tray means the window was destroyed rather than hidden
// (crash, or the user chose quit while a download was finishing). Keep the
// process alive only when there is a tray to bring it back.
app.on('window-all-closed', () => {
  if (!tray || quitting) app.quit();
});

// Every real quit path (tray menu, installer hand-off) must pass the close
// guard above.
app.on('before-quit', () => { quitting = true; });
