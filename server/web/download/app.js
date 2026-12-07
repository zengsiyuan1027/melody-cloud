(function () {
  var info = null;
  var timer = null;
  var started = false;
  var elVer = document.getElementById('ver');
  var elTag = document.getElementById('tag');
  var elMeta = document.getElementById('meta');
  var elStatus = document.getElementById('status');
  var elQuota = document.getElementById('quota');
  var elHash = document.getElementById('hash');
  var elBtn = document.getElementById('dl');
  var elBar = document.getElementById('bar');
  var elNotes = document.getElementById('notes');
  var elNotesBox = document.getElementById('notesBox');
  var elWx = document.getElementById('wx');

  var params = new URLSearchParams(location.search);
  var waitParam = parseInt(params.get('wait') || '0', 10) || 0;

  if (/MicroMessenger/i.test(navigator.userAgent)) {
    elWx.style.display = 'block';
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

  function say(text, kind) {
    elStatus.textContent = text;
    elStatus.className = 'status' + (kind ? ' ' + kind : '');
  }

  function remainText() {
    if (!info) return '—';
    if (info.unlimited) return '本机下载不限次数';
    if (!info.allowed) return '本机今日额度已用完，稍后可再下载';
    return '本机今日还可下载 ' + info.remaining_day + ' 次 · 本小时剩余 '
      + info.remaining_hour + ' 次';
  }

  function render() {
    if (!info || !info.latest) {
      elVer.textContent = '暂无版本';
      elBtn.disabled = true;
      say('服务端还没有发布安装包。', 'bad');
      return;
    }
    var l = info.latest;
    elVer.textContent = l.version_name;
    elTag.hidden = false;
    elMeta.innerHTML =
      '<span>版本号 <b>' + l.version_code + '</b></span>' +
      '<span>大小 <b>' + size(l.size) + '</b></span>' +
      (l.published_at ? '<span>发布于 <b>' + day(l.published_at) + '</b></span>' : '');
    if (l.notes) {
      elNotes.textContent = l.notes;
      elNotesBox.hidden = false;
    }
    if (l.sha256) {
      var full = l.sha256;
      var short = full.length > 26 ? full.slice(0, 16) + '…' + full.slice(-8) : full;
      elHash.innerHTML = 'sha256 <code title="' + full + '">' + short + '</code>';
    }
    elQuota.textContent = remainText();

    var blocked = waitParam > 0 || !info.allowed;
    var left = Math.max(waitParam, info.retry_after || 0);
    if (blocked) {
      tick(left);
      return;
    }
    elBtn.textContent = '下载 ' + l.version_name;
    say('即将开始下载…', 'ok');
    elBar.style.display = 'block';
    setTimeout(autoStart, 600);
  }

  function tick(left) {
    clearInterval(timer);
    function paint() {
      if (left <= 0) {
        clearInterval(timer);
        say('可以重新下载了。', 'ok');
        elBtn.disabled = false;
        elBtn.textContent = '重新下载';
        elBar.style.display = 'none';
        return;
      }
      var m = Math.floor(left / 60), s = left % 60;
      var t = (m > 0 ? m + ' 分 ' : '') + s + ' 秒';
      say('本机下载次数已达上限，' + t + '后可再下载', 'warn');
      left -= 1;
    }
    elBar.style.display = 'none';
    elBtn.disabled = true;
    elBtn.textContent = '暂时无法下载';
    paint();
    timer = setInterval(paint, 1000);
  }

  function autoStart() {
    if (started) return;
    started = true;
    say('正在开始下载…', 'ok');
    elBar.style.display = 'block';
    setTimeout(function () {
      elBar.style.display = 'none';
      say('已开始下载。若没有反应，点上面的按钮重试。', 'ok');
    }, 2500);
    go();
  }

  function go() {
    var url = (info && info.latest && info.latest.download_url)
      || '/api/app/download/latest';
    location.href = url;
  }

  function load() {
    fetch('/api/app/download/info', { headers: { 'Accept': 'application/json' } })
      .then(function (r) { return r.json(); })
      .then(function (data) {
        info = data;
        render();
      })
      .catch(function () {
        elVer.textContent = '加载失败';
        elBtn.textContent = '直接下载';
        say('无法获取版本信息，点按钮可直接尝试下载。', 'warn');
      });
  }

  elBtn.addEventListener('click', function () {
    if (elBtn.disabled) return;
    if (!started) {
      started = true;
      say('正在开始下载…', 'ok');
      elBar.style.display = 'block';
      setTimeout(function () { elBar.style.display = 'none'; }, 2500);
      go();
      return;
    }
    location.reload();
  });

  load();
})();
