/* Melody 下载页脚本
   顶栏状态、移动菜单、滚动进场，以及两张平台下载卡。
   首屏那两颗按钮读的是同一份版本信息，所以加载完成前禁用，
   免得用户点下去只拿到一个 404 或旧链接。
   无内联脚本、无外部依赖：CSP 只放行同源脚本。 */

(function () {
  'use strict';

  var params = new URLSearchParams(location.search);

  /* ───────────────────────── 微信内置浏览器 ───────────────────────── */

  var wx = document.getElementById('wx');
  if (wx && /MicroMessenger/i.test(navigator.userAgent)) {
    wx.style.display = 'block';
    document.body.classList.add('has-wx');
  }

  /* ───────────────────────── 顶栏 ───────────────────────── */

  var hdr = document.getElementById('hdr');
  var nav = document.getElementById('nav');
  var menuBtn = document.getElementById('menuBtn');

  function onScroll() {
    if (hdr) hdr.classList.toggle('scrolled', window.scrollY > 8);
  }
  onScroll();
  window.addEventListener('scroll', onScroll, { passive: true });

  function closeMenu() {
    if (!nav || !menuBtn) return;
    nav.classList.remove('open');
    menuBtn.setAttribute('aria-expanded', 'false');
  }

  if (menuBtn && nav) {
    menuBtn.addEventListener('click', function () {
      var open = nav.classList.toggle('open');
      menuBtn.setAttribute('aria-expanded', open ? 'true' : 'false');
    });
    nav.addEventListener('click', function (e) {
      if (e.target && e.target.tagName === 'A') closeMenu();
    });
    document.addEventListener('click', function (e) {
      if (!nav.classList.contains('open')) return;
      if (nav.contains(e.target) || menuBtn.contains(e.target)) return;
      closeMenu();
    });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') closeMenu();
    });
  }

  /* ───────────────────────── 滚动进场 ───────────────────────── */

  /* 内容默认可见，脚本只把「还没滚到」的元素先藏起来。
     脚本挂了、观察器不触发，页面也照常可读，不会白屏。 */
  var items = [].slice.call(document.querySelectorAll('.reveal'));
  var motionOk = 'IntersectionObserver' in window &&
    !window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  if (motionOk && items.length) {
    items.forEach(function (el) { el.classList.add('pre'); });

    var show = function (el) {
      el.classList.remove('pre');
      el.classList.add('in');
    };

    var io = new IntersectionObserver(function (entries) {
      entries.forEach(function (entry) {
        if (!entry.isIntersecting) return;
        show(entry.target);
        io.unobserve(entry.target);
      });
    }, { rootMargin: '0px 0px -8% 0px', threshold: 0.08 });

    items.forEach(function (el) { io.observe(el); });

    items.forEach(function (el) {
      var r = el.getBoundingClientRect();
      if (r.top < window.innerHeight * 0.94 && r.bottom > 0) show(el);
    });

    // 无头浏览器和后台标签页可能一直不派发观察回调；
    // 一秒多还没亮过就把全部内容放出来，动画可以丢，内容不能丢。
    setTimeout(function () {
      if (!document.querySelector('.reveal.in')) {
        items.forEach(function (el) { show(el); });
      }
    }, 1200);
  }

  /* ───────────────────────── 版本与下载 ───────────────────────── */

  function size(n) {
    n = Number(n) || 0;
    return n < 1048576 ? (n / 1024).toFixed(0) + ' KB'
                       : (n / 1048576).toFixed(1) + ' MB';
  }

  function day(ts) {
    if (!ts) return '—';
    var d = new Date(ts * 1000);
    function p(x) { return (x < 10 ? '0' : '') + x; }
    return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate());
  }

  function fact(dt, dd) {
    return '<div><dt>' + dt + '</dt><dd>' + dd + '</dd></div>';
  }

  var cards = {};

  /* 一台设备一个平台一套额度：下 APK 不该吃掉 Windows 的次数，
     所以两张卡各自打自己的 info 接口，也各自跑倒计时。 */
  function card(cfg) {
    var el = {
      ver: document.getElementById(cfg.p + '_ver'),
      meta: document.getElementById(cfg.p + '_meta'),
      status: document.getElementById(cfg.p + '_status'),
      quota: document.getElementById(cfg.p + '_quota'),
      hash: document.getElementById(cfg.p + '_hash'),
      btn: document.getElementById(cfg.p + '_dl'),
      bar: document.getElementById(cfg.p + '_bar'),
      notes: document.getElementById(cfg.p + '_notes'),
      notesBox: document.getElementById(cfg.p + '_notesBox')
    };
    if (!el.btn) return null;

    var info = null;
    var timer = null;
    var locked = false;
    var waitParam = parseInt(params.get(cfg.waitKey) || '0', 10) || 0;

    var api = {
      ready: false,
      download: function () {
        if (!api.ready || locked) return false;
        start();
        return true;
      }
    };

    function say(text, kind) {
      el.status.textContent = text;
      el.status.className = 'dl-status' + (kind ? ' ' + kind : '');
    }

    function remainText() {
      if (!info) return '—';
      if (info.unlimited) return '本机下载不限次数';
      if (!info.allowed) return '本机额度已用完，稍后可再下载';
      return '本机今日还可下载 ' + info.remaining_day + ' 次 · 本小时剩余 '
        + info.remaining_hour + ' 次';
    }

    function note() {
      if (el.notes && el.notesBox && info && info.latest && info.latest.notes) {
        el.notes.textContent = info.latest.notes;
        el.notesBox.hidden = false;
      }
    }

    function tick(left) {
      clearInterval(timer);
      function paint() {
        if (left <= 0) {
          clearInterval(timer);
          say('可以重新下载了。', 'ok');
          el.btn.disabled = false;
          el.btn.textContent = '重新下载';
          el.bar.style.display = 'none';
          return;
        }
        var m = Math.floor(left / 60), s = left % 60;
        var t = (m > 0 ? m + ' 分 ' : '') + s + ' 秒';
        say('本机下载次数已达上限，' + t + '后可再下载', 'warn');
        left -= 1;
      }
      el.bar.style.display = 'none';
      el.btn.disabled = true;
      el.btn.textContent = '暂时无法下载';
      paint();
      timer = setInterval(paint, 1000);
    }

    function render() {
      if (!info || !info.latest) {
        el.ver.textContent = '—';
        el.btn.disabled = true;
        el.btn.textContent = '暂未发布';
        say(cfg.empty, 'bad');
        return;
      }
      var l = info.latest;
      el.ver.textContent = 'v' + l.version_name;
      el.meta.innerHTML =
        fact('大小', size(l.size)) +
        fact('发布', day(l.published_at)) +
        fact('要求', cfg.req);
      note();
      if (l.sha256) {
        var full = l.sha256;
        var short = full.length > 26 ? full.slice(0, 16) + '…' + full.slice(-8) : full;
        el.hash.innerHTML = 'sha256 <code title="' + full + '">' + short + '</code>';
      }
      el.quota.textContent = remainText();

      var blocked = waitParam > 0 || !info.allowed;
      var left = Math.max(waitParam, info.retry_after || 0);
      if (blocked) {
        tick(left);
        return;
      }
      el.btn.disabled = false;
      el.btn.textContent = '下载 ' + cfg.name + ' ' + l.version_name;
      say('安装包 ' + size(l.size) + '，点上面的按钮开始。', 'ok');
      api.ready = true;
      cfg.onReady(l);
    }

    function start() {
      if (locked) return;
      var url = (info && info.latest && info.latest.download_url) || cfg.fallback;
      locked = true;
      // 点下去就开始下载，页面不跳转；8 秒内锁住按钮，免得双击用掉两次额度
      el.btn.disabled = true;
      el.btn.textContent = '正在开始下载…';
      el.bar.style.display = 'block';
      say('已开始下载。若没有反应，等几秒后再点一次。', 'ok');
      location.href = url;
      setTimeout(function () {
        locked = false;
        el.bar.style.display = 'none';
        el.btn.disabled = false;
        el.btn.textContent = '重新下载';
      }, 8000);
    }

    function load() {
      fetch(cfg.infoUrl, { headers: { 'Accept': 'application/json' } })
        .then(function (r) {
          // 限流或 5xx 时接口也会回 JSON，但里面没有 latest。
          // 直接当成功处理会让卡片显示成「暂未发布」，比不显示更误导。
          if (!r.ok) throw new Error('http ' + r.status);
          return r.json();
        })
        .then(function (data) {
          if (!data || !('latest' in data)) throw new Error('bad body');
          info = data;
          render();
        })
        .catch(function () {
          el.ver.textContent = '—';
          el.btn.disabled = false;
          el.btn.textContent = '直接下载';
          say('无法获取版本信息，点按钮可直接尝试下载。', 'warn');
          api.ready = true;
          if (cfg.onReady) cfg.onReady(null);
        });
    }

    el.btn.addEventListener('click', start);
    load();
    api.el = el;
    return api;
  }

  /* 首屏两颗按钮：文案带上版本和大小，点下去走同一套下载逻辑 */

  var seen = {};
  var relText = document.getElementById('relText');

  function noteRelease(key, ver) {
    seen[key] = ver;
    var parts = [];
    if (seen.d) parts.push('Windows ' + seen.d);
    if (seen.a) parts.push('Android ' + seen.a);
    if (relText && parts.length) {
      relText.textContent = parts.join(' · ') + ' 已发布';
    }
  }

  function hero(cfg) {
    var btn = document.getElementById(cfg.btn);
    var meta = document.getElementById(cfg.meta);
    if (!btn) return;
    btn.addEventListener('click', function (e) {
      e.preventDefault();
      var api = cards[cfg.key];
      if (api && api.download()) {
        // 首屏也要给出反馈：光改下面卡片上的按钮，用户看不见
        if (meta) {
          var was = meta.textContent;
          meta.textContent = '正在开始下载…';
          setTimeout(function () { meta.textContent = was; }, 6000);
        }
        btn.classList.add('is-busy');
        setTimeout(function () { btn.classList.remove('is-busy'); }, 6000);
        return;
      }
      // 还没读到版本，就先带用户去卡片旁边等着
      document.getElementById(cfg.anchor).scrollIntoView({ behavior: 'smooth', block: 'center' });
    });
  }

  hero({ key: 'd', btn: 'hero-win', meta: 'hero-win-meta', anchor: 'card-desktop' });
  hero({ key: 'a', btn: 'hero-and', meta: 'hero-and-meta', anchor: 'card-android' });

  cards.a = card({
    p: 'a',
    name: 'Android',
    infoUrl: '/api/app/download/info',
    fallback: '/api/app/download/latest',
    waitKey: 'wait',
    req: 'Android 8.0+',
    empty: '服务端还没有发布 Android 安装包。',
    onReady: function (l) {
      var btn = document.getElementById('hero-and');
      var meta = document.getElementById('hero-and-meta');
      if (btn) btn.setAttribute('aria-disabled', 'false');
      if (meta) meta.textContent = l ? 'v' + l.version_name + ' · ' + size(l.size) : 'APK 直接安装';
      if (l) noteRelease('a', l.version_name);
    }
  });

  cards.d = card({
    p: 'd',
    name: 'Windows',
    infoUrl: '/api/desktop/download/info',
    fallback: '/api/desktop/download/latest',
    waitKey: 'win_wait',
    req: 'Windows 7–11',
    empty: '服务端还没有发布 Windows 安装包。',
    onReady: function (l) {
      var btn = document.getElementById('hero-win');
      var meta = document.getElementById('hero-win-meta');
      if (btn) btn.setAttribute('aria-disabled', 'false');
      if (meta) meta.textContent = l ? 'v' + l.version_name + ' · ' + size(l.size) : '安装程序';
      if (l) noteRelease('d', l.version_name);
    }
  });

  /* 安卓手机上把 Android 排到前面，省得手指往下找 */
  if (/Android/i.test(navigator.userAgent)) {
    var box = document.querySelector('.plat-btns');
    var and = document.getElementById('hero-and');
    if (box && and && and.parentNode === box) {
      box.insertBefore(and, box.firstChild);
      and.classList.add('is-rec');
      var em = and.querySelector('em');
      if (em) em.textContent = '推荐 · 点这里下载';
    }
  }
})();
