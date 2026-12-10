/* Melody 落地页脚本：滚动进场、顶栏状态、移动菜单，
   以及两个平台下载卡（版本、大小、校验值、按设备计数的下载额度）。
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

    // 首屏那几张不等滚动，同步点亮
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

  /* ───────────────────────── 下载卡 ───────────────────────── */

  function size(n) {
    n = Number(n) || 0;
    return n < 1048576 ? (n / 1024).toFixed(0) + ' KB'
                       : (n / 1048576).toFixed(1) + ' MB';
  }

  function day(ts) {
    if (!ts) return '';
    var d = new Date(ts * 1000);
    function p(x) { return (x < 10 ? '0' : '') + x; }
    return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate());
  }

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
    if (!el.btn) return;

    var info = null;
    var timer = null;
    var waitParam = parseInt(params.get(cfg.waitKey) || '0', 10) || 0;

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
      el.ver.textContent = l.version_name;
      el.meta.innerHTML =
        '<span>大小<b>' + size(l.size) + '</b></span>' +
        '<span>发布<b>' + (l.published_at ? day(l.published_at) : '—') + '</b></span>' +
        '<span>要求<b>' + cfg.req + '</b></span>';
      if (l.notes) {
        el.notes.textContent = l.notes;
        el.notesBox.hidden = false;
      }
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
      el.btn.textContent = '下载 ' + l.version_name;
      say('安装包约 ' + size(l.size) + '，点上面的按钮开始。', 'ok');
    }

    function go() {
      var url = (info && info.latest && info.latest.download_url) || cfg.fallback;
      location.href = url;
    }

    function load() {
      fetch(cfg.infoUrl, { headers: { 'Accept': 'application/json' } })
        .then(function (r) { return r.json(); })
        .then(function (data) {
          info = data;
          render();
        })
        .catch(function () {
          el.ver.textContent = '—';
          el.btn.disabled = false;
          el.btn.textContent = '直接下载';
          say('无法获取版本信息，点按钮可直接尝试下载。', 'warn');
        });
    }

    el.btn.addEventListener('click', function () {
      if (el.btn.disabled) return;
      if (info && !info.allowed) return;
      // 点下去就开始下载，页面不跳转；8 秒内锁住按钮，免得双击用掉两次额度
      el.btn.disabled = true;
      el.btn.textContent = '正在开始下载…';
      el.bar.style.display = 'block';
      say('已开始下载。若没有反应，等几秒后再点一次。', 'ok');
      go();
      setTimeout(function () {
        el.bar.style.display = 'none';
        el.btn.disabled = false;
        el.btn.textContent = '重新下载';
      }, 8000);
    });

    load();
  }

  card({
    p: 'a',
    infoUrl: '/api/app/download/info',
    fallback: '/api/app/download/latest',
    waitKey: 'wait',
    req: 'Android 8.0+',
    empty: '服务端还没有发布 Android 安装包。'
  });

  card({
    p: 'd',
    infoUrl: '/api/desktop/download/info',
    fallback: '/api/desktop/download/latest',
    waitKey: 'win_wait',
    req: 'Windows 7–11',
    empty: '服务端还没有发布 Windows 安装包。'
  });
})();
