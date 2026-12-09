(function () {
  var params = new URLSearchParams(location.search);

  if (/MicroMessenger/i.test(navigator.userAgent)) {
    document.getElementById('wx').style.display = 'block';
  }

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

  /* One card per platform. They share the look and the countdown, but each
     hits its own info endpoint and its own per-IP allowance: downloading the
     APK must not eat into the Windows quota. */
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
    var info = null;
    var timer = null;
    var waitParam = parseInt(params.get(cfg.waitKey) || '0', 10) || 0;

    function say(text, kind) {
      el.status.textContent = text;
      el.status.className = 'status' + (kind ? ' ' + kind : '');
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
        el.ver.textContent = '暂无版本';
        el.btn.disabled = true;
        el.btn.textContent = '暂未发布';
        say(cfg.empty, 'bad');
        return;
      }
      var l = info.latest;
      el.ver.textContent = l.version_name;
      el.meta.innerHTML =
        '<span>版本号 <b>' + l.version_code + '</b></span>' +
        '<span>大小 <b>' + size(l.size) + '</b></span>' +
        (l.published_at ? '<span>发布于 <b>' + day(l.published_at) + '</b></span>' : '');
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
      say('点上面的按钮开始下载。', 'ok');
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
          el.ver.textContent = '加载失败';
          el.btn.disabled = false;
          el.btn.textContent = '直接下载';
          say('无法获取版本信息，点按钮可直接尝试下载。', 'warn');
        });
    }

    el.btn.addEventListener('click', function () {
      if (el.btn.disabled) return;
      if (info && !info.allowed) return;
      // A download navigates to the file and the page stays put, so guard
      // against a double click spending two units of the hourly allowance.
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
    empty: '服务端还没有发布 Android 安装包。'
  });

  card({
    p: 'd',
    infoUrl: '/api/desktop/download/info',
    fallback: '/api/desktop/download/latest',
    waitKey: 'win_wait',
    empty: '服务端还没有发布 Windows 安装包。'
  });
})();
