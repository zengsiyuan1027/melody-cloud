/* Melody Cloud - frontend */
(function () {
  "use strict";

  var token = localStorage.getItem("mc_token") || "";
  var state = {
    user: null,
    tracks: [],
    playlists: [],
    view: { type: "all", id: null, name: "全部音乐" },
    queue: [],
    index: -1,
    search: "",
    authMode: "login"
  };

  var $ = function (id) { return document.getElementById(id); };

  var VIDEO_EXT = { mp4: 1, m4v: 1, mov: 1, webm: 1, mkv: 1, avi: 1 };

  function isVideo(t) {
    return !!t && !!VIDEO_EXT[String(t.ext || "").toLowerCase()];
  }

  function el(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined && text !== null) n.textContent = text;
    return n;
  }

  function toast(msg, bad) {
    var t = el("div", "toast" + (bad ? " bad" : ""), msg);
    $("toasts").appendChild(t);
    setTimeout(function () { t.remove(); }, 3200);
  }

  function fmtSize(bytes) {
    if (!bytes) return "0 B";
    var u = ["B", "KB", "MB", "GB"], i = 0, n = bytes;
    while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
    return (i === 0 ? n : n.toFixed(n < 10 ? 1 : 0)) + " " + u[i];
  }

  function fmtTime(s) {
    if (!isFinite(s) || s < 0) s = 0;
    var m = Math.floor(s / 60), r = Math.floor(s % 60);
    return m + ":" + (r < 10 ? "0" : "") + r;
  }

  function fmtDate(ts) {
    var d = new Date(ts * 1000);
    return d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") +
           "-" + String(d.getDate()).padStart(2, "0");
  }

  function showAuth() {
    $("shell").classList.add("hidden");
    $("auth").classList.remove("hidden");
    $("password").value = "";
  }

  function showApp() {
    $("auth").classList.add("hidden");
    $("shell").classList.remove("hidden");
  }

  // ------------------------------------------------------------- api

  function api(path, options) {
    options = options || {};
    var headers = options.headers || {};
    if (token) headers["Authorization"] = "Bearer " + token;
    if (options.body && !(options.body instanceof FormData)) {
      headers["Content-Type"] = "application/json";
      options.body = JSON.stringify(options.body);
    }
    return fetch(path, {
      method: options.method || "GET",
      headers: headers,
      body: options.body,
      credentials: "same-origin"
    }).then(function (res) {
      if (res.status === 204) return null;
      return res.json().catch(function () { return {}; }).then(function (data) {
        if (!res.ok) {
          if (res.status === 401 && token) {
            signOutLocal();
            throw new Error(data.error || "登录已失效");
          }
          throw new Error(data.error || ("请求失败 " + res.status));
        }
        return data;
      });
    });
  }

  function signOutLocal() {
    token = "";
    localStorage.removeItem("mc_token");
    state.user = null;
    var a = $("audio");
    if (a) a.pause();
    showAuth();
  }

  // ------------------------------------------------------------- auth

  $("authTabs").addEventListener("click", function (e) {
    var btn = e.target.closest(".tab");
    if (!btn) return;
    state.authMode = btn.dataset.mode;
    Array.prototype.forEach.call(this.children, function (b) {
      b.classList.toggle("active", b === btn);
    });
    $("codeField").classList.toggle("hidden", state.authMode !== "register");
    $("authSubmit").textContent = state.authMode === "register" ? "注册并登录" : "登录";
    $("password").setAttribute("autocomplete",
      state.authMode === "register" ? "new-password" : "current-password");
    $("authError").classList.add("hidden");
  });

  $("authForm").addEventListener("submit", function (e) {
    e.preventDefault();
    var username = $("username").value.trim();
    var password = $("password").value;
    var body = { username: username, password: password };
    if (state.authMode === "register") body.code = $("code").value.trim();

    var btn = $("authSubmit");
    btn.disabled = true;
    btn.textContent = "请稍候…";

    api("/api/auth/" + state.authMode, { method: "POST", body: body })
      .then(function (data) {
        token = data.token;
        localStorage.setItem("mc_token", token);
        state.user = data.user;
        showApp();
        boot();
      })
      .catch(function (err) {
        var box = $("authError");
        box.textContent = err.message;
        box.classList.remove("hidden");
      })
      .finally(function () {
        btn.disabled = false;
        btn.textContent = state.authMode === "register" ? "注册并登录" : "登录";
      });
  });

  // ------------------------------------------------------------- data

  function loadTracks() {
    var url = "/api/tracks";
    var params = [];
    if (state.search) params.push("q=" + encodeURIComponent(state.search));
    if (state.view.type === "fav") params.push("favorite=1");
    if (params.length) url += "?" + params.join("&");

    var p = state.view.type === "playlist"
      ? api("/api/playlists/" + state.view.id)
      : api(url);

    return p.then(function (data) {
      state.tracks = state.view.type === "playlist"
        ? (data.playlist ? data.playlist.tracks : [])
        : data.tracks;
      state.queue = state.tracks.slice();
      renderTracks();
    }).catch(function (err) { toast(err.message, true); });
  }

  function loadPlaylists() {
    return api("/api/playlists").then(function (data) {
      state.playlists = data.playlists || [];
      renderPlaylists();
    }).catch(function () {});
  }

  function refreshQuota() {
    return api("/api/me").then(function (data) {
      state.user = data.user;
      paintQuota();
    }).catch(function () {});
  }

  function paintQuota() {
    if (!state.user) return;
    var used = state.user.used_bytes, quota = state.user.quota_bytes;
    var pct = quota ? Math.min(100, used / quota * 100) : 0;
    $("quotaBar").style.width = pct.toFixed(1) + "%";
    $("quotaText").textContent = fmtSize(used) + " / " + fmtSize(quota);
    $("menuName").textContent = state.user.username;
    $("menuQuota").textContent = fmtSize(used) + " / " + fmtSize(quota);
    $("userBtn").textContent = state.user.username.slice(0, 1).toUpperCase();
    $("adminEntry").classList.toggle("hidden", !state.user.is_admin);
  }

  // ------------------------------------------------------------- render

  function renderPlaylists() {
    var box = $("playlistList");
    box.textContent = "";
    state.playlists.forEach(function (pl) {
      var b = el("button", "pl-item" + (
        state.view.type === "playlist" && state.view.id === pl.id ? " active" : ""));
      b.appendChild(el("span", null, pl.name));
      b.appendChild(el("em", "pl-count", String(pl.count)));
      b.addEventListener("click", function () {
        setView({ type: "playlist", id: pl.id, name: pl.name });
      });
      box.appendChild(b);
    });
    if (!state.playlists.length) {
      box.appendChild(el("p", "muted", "还没有歌单")).style.padding = "6px 12px";
    }
  }

  function renderTracks() {
    var list = $("trackList");
    list.textContent = "";
    var playingId = currentTrack() ? currentTrack().id : null;

    state.tracks.forEach(function (t, i) {
      var row = el("div", "row" + (t.id === playingId ? " playing" : ""));
      row.appendChild(el("div", "idx", String(i + 1)));

      var main = el("div");
      main.appendChild(el("div", "t-title", t.title));
      main.appendChild(el("div", "t-sub", t.artist || (t.album || "未知歌手")));
      row.appendChild(main);

      row.appendChild(el("div", "t-album", t.album || "—"));
      row.appendChild(el("div", "t-size", fmtSize(t.size)));
      row.appendChild(el("div", "t-ext" + (isVideo(t) ? " mv" : ""),
        isVideo(t) ? "MV" : t.ext));

      var actions = el("div", "actions");
      var fav = el("button", "icon-btn" + (t.favorite ? " on" : ""), "♥");
      fav.title = "收藏";
      fav.addEventListener("click", function (e) {
        e.stopPropagation();
        api("/api/tracks/" + t.id, { method: "PATCH", body: { favorite: !t.favorite } })
          .then(function () { t.favorite = !t.favorite; renderTracks(); });
      });

      var more = el("button", "icon-btn", "⋯");
      more.title = "更多";
      more.addEventListener("click", function (e) {
        e.stopPropagation();
        trackMenu(t);
      });

      actions.appendChild(fav);
      actions.appendChild(more);
      row.appendChild(actions);

      row.addEventListener("dblclick", function () { playAt(i); });
      row.addEventListener("click", function (e) {
        if (e.target.closest(".actions")) return;
        playAt(i);
      });
      list.appendChild(row);
    });

    var empty = !state.tracks.length;
    $("empty").classList.toggle("hidden", !empty);
    $("viewCount").textContent = state.tracks.length ? state.tracks.length + " 首" : "";
    $("viewTitle").textContent = state.view.name;
  }

  function setView(view) {
    state.view = view;
    state.search = "";
    $("search").value = "";
    Array.prototype.forEach.call(document.querySelectorAll(".nav"), function (n) {
      n.classList.toggle("active",
        (view.type === "all" && n.dataset.view === "all") ||
        (view.type === "fav" && n.dataset.view === "fav"));
    });
    renderPlaylists();
    loadTracks();
  }

  // ------------------------------------------------------------- player

  var audio = $("audio");
  var video = $("mvVideo");
  var mvLayer = $("mvLayer");

  // 视频和音频共用一条播放条：mvOn 决定当前听谁。
  var mvOn = false;

  function media() {
    return mvOn ? video : audio;
  }

  function currentTrack() {
    return state.queue[state.index] || null;
  }

  function syncNowPlaying(t) {
    $("nowTitle").textContent = t.title;
    $("nowArtist").textContent = t.artist || "未知歌手";
    $("cover").textContent = isVideo(t) ? "▶" : "♪";
  }

  function playAt(i) {
    if (i < 0 || i >= state.queue.length) return;
    state.index = i;
    var t = state.queue[i];
    syncNowPlaying(t);
    renderTracks();

    if (isVideo(t)) {
      audio.pause();
      audio.removeAttribute("src");
      audio.load();
      openMV(t);
      return;
    }

    closeMV();
    audio.src = "/api/tracks/" + t.id + "/stream";
    audio.play().catch(function (err) {
      if (String(err).indexOf("NotAllowed") === -1) toast("无法播放：" + t.title, true);
    });
    $("playBtn").textContent = "❚❚";
  }

  // ------------------------------------------------------------- mv layer

  function openMV(t) {
    mvOn = true;
    mvLayer.classList.remove("hidden");
    $("mvTitle").textContent = t.title;
    $("mvSub").textContent = (t.artist || "未知歌手") + (t.album ? " · " + t.album : "");
    $("mvDownload").href = "/api/tracks/" + t.id + "/stream?download=1";

    var note = $("mvNote");
    var mime = t.mime || "";
    // canPlayType 对 mkv / avi 返回空串，正好用来判断要不要退回下载
    var ok = mime ? video.canPlayType(mime) : "maybe";

    if (!ok) {
      video.classList.add("hidden");
      video.removeAttribute("src");
      video.load();
      note.classList.remove("hidden");
      note.textContent = "浏览器解不了 ." + t.ext + " 这种封装。点右上角「下载原文件」，"
        + "用本地播放器看；mp4（H.264）在浏览器里可以直接播。";
      $("playBtn").textContent = "▶";
      return;
    }

    video.classList.remove("hidden");
    note.classList.add("hidden");
    video.src = "/api/tracks/" + t.id + "/stream";
    video.play().catch(function (err) {
      if (String(err).indexOf("NotAllowed") === -1) {
        note.classList.remove("hidden");
        note.textContent = "这个文件浏览器解不了（可能是 HEVC 编码）。点右上角「下载原文件」用本地播放器打开。";
      }
    });
  }

  function closeMV() {
    if (!mvOn) return;
    mvOn = false;
    video.pause();
    video.removeAttribute("src");
    video.load();
    mvLayer.classList.add("hidden");
    $("playBtn").textContent = "▶";
  }

  $("mvClose").addEventListener("click", function () {
    closeMV();
  });

  mvLayer.addEventListener("click", function (e) {
    if (e.target === mvLayer) closeMV();
  });

  document.addEventListener("keydown", function (e) {
    if (e.key === "Escape" && mvOn) closeMV();
  });

  video.addEventListener("error", function () {
    if (!mvOn || !video.getAttribute("src")) return;
    var note = $("mvNote");
    note.classList.remove("hidden");
    note.textContent = "这个文件浏览器解不了（可能是 HEVC 编码）。点右上角「下载原文件」用本地播放器打开。";
  });

  // ------------------------------------------------------------- controls

  function bindMedia(m) {
    m.addEventListener("play", function () {
      if (m === media()) $("playBtn").textContent = "❚❚";
    });
    m.addEventListener("pause", function () {
      if (m === media() && !m.ended) $("playBtn").textContent = "▶";
    });
    m.addEventListener("timeupdate", function () {
      if (m !== media() || !m.duration) return;
      $("seek").value = String(m.currentTime / m.duration * 1000);
      $("curTime").textContent = fmtTime(m.currentTime);
      $("durTime").textContent = fmtTime(m.duration);
      if ("mediaSession" in navigator) {
        try {
          navigator.mediaSession.metadata = new MediaMetadata({
            title: currentTrack() ? currentTrack().title : "",
            artist: currentTrack() ? (currentTrack().artist || "未知歌手") : "",
            album: currentTrack() ? (currentTrack().album || "") : ""
          });
        } catch (e) {}
      }
    });
    m.addEventListener("ended", function () {
      if (m !== media() || !state.queue.length) return;
      playAt((state.index + 1) % state.queue.length);
    });
  }

  bindMedia(audio);
  bindMedia(video);

  audio.addEventListener("error", function () {
    if (audio.getAttribute("src") && !mvOn) toast("播放失败，可能登录已过期", true);
  });

  $("playBtn").addEventListener("click", function () {
    if (!state.queue.length) { toast("先上传或选择一首歌"); return; }
    if (mvOn && !video.getAttribute("src")) {
      toast("这个格式浏览器解不了，先下载原文件");
      return;
    }
    var m = media();
    if (!m.getAttribute("src")) { playAt(state.index >= 0 ? state.index : 0); return; }
    if (m.paused) m.play(); else m.pause();
  });

  $("prevBtn").addEventListener("click", function () {
    if (!state.queue.length) return;
    if (media().currentTime > 3) { media().currentTime = 0; return; }
    playAt((state.index - 1 + state.queue.length) % state.queue.length);
  });

  $("nextBtn").addEventListener("click", function () {
    if (!state.queue.length) return;
    playAt((state.index + 1) % state.queue.length);
  });

  $("seek").addEventListener("input", function () {
    var m = media();
    if (m.duration) $("curTime").textContent = fmtTime(this.value / 1000 * m.duration);
  });
  $("seek").addEventListener("change", function () {
    var m = media();
    if (m.duration) m.currentTime = this.value / 1000 * m.duration;
  });

  $("volume").addEventListener("input", function () {
    audio.volume = this.value / 100;
    video.volume = this.value / 100;
    localStorage.setItem("mc_volume", this.value);
  });

  var savedVol = Number(localStorage.getItem("mc_volume") || 100) / 100;
  audio.volume = savedVol;
  video.volume = savedVol;

  // ------------------------------------------------------------- upload

  function uploadFiles(files) {
    if (!files || !files.length) return;
    var panel = $("uploadPanel");
    panel.classList.remove("hidden");
    var list = $("upList");
    var total = files.length, done = 0;
    $("upCount").textContent = "0/" + total;

    Array.prototype.forEach.call(files, function (file) {
      var item = el("div", "up-item");
      var head = el("div", "nm");
      head.appendChild(el("span", null, file.name));
      var pct = el("span", "muted", "0%");
      head.appendChild(pct);
      var bar = el("div", "up-bar");
      var fill = el("i");
      bar.appendChild(fill);
      item.appendChild(head);
      item.appendChild(bar);
      list.appendChild(item);

      var form = new FormData();
      form.append("file", file);
      // 服务端要求每个上传都说明来源，否则按"旧客户端"拒收
      form.append("source", "manual");

      var xhr = new XMLHttpRequest();
      xhr.open("POST", "/api/tracks");
      xhr.setRequestHeader("Authorization", "Bearer " + token);
      xhr.upload.addEventListener("progress", function (e) {
        if (!e.lengthComputable) return;
        var p = Math.round(e.loaded / e.total * 100);
        fill.style.width = p + "%";
        pct.textContent = p + "%";
      });
      xhr.addEventListener("load", function () {
        done++;
        $("upCount").textContent = done + "/" + total;
        if (xhr.status === 200) {
          fill.style.width = "100%";
          pct.textContent = "完成";
          var res = {};
          try { res = JSON.parse(xhr.responseText); } catch (e) {}
          if (res.duplicate) pct.textContent = "已存在";
        } else {
          fill.style.background = "#ff6b6b";
          var msg = "失败";
          try { msg = JSON.parse(xhr.responseText).error || msg; } catch (e) {}
          pct.textContent = msg;
        }
        if (done === total) {
          setTimeout(function () {
            panel.classList.add("hidden");
            list.textContent = "";
          }, 1800);
          loadTracks();
          refreshQuota();
        }
      });
      xhr.addEventListener("error", function () {
        done++;
        fill.style.background = "#ff6b6b";
        pct.textContent = "网络错误";
        $("upCount").textContent = done + "/" + total;
      });
      xhr.send(form);
    });
  }

  $("uploadBtn").addEventListener("click", function () { $("filePicker").click(); });
  $("pickBtn").addEventListener("click", function () { $("filePicker").click(); });
  $("filePicker").addEventListener("change", function () {
    uploadFiles(this.files);
    this.value = "";
  });

  var drop = $("dropzone");
  ["dragenter", "dragover"].forEach(function (ev) {
    drop.addEventListener(ev, function (e) {
      e.preventDefault();
      drop.classList.add("over");
    });
  });
  ["dragleave", "drop"].forEach(function (ev) {
    drop.addEventListener(ev, function (e) {
      e.preventDefault();
      drop.classList.remove("over");
    });
  });
  drop.addEventListener("drop", function (e) {
    uploadFiles(e.dataTransfer.files);
  });

  // ------------------------------------------------------------- modal

  var modalOk = null;

  function openModal(title, build, onOk, okLabel) {
    $("modalTitle").textContent = title;
    var body = $("modalBody");
    body.textContent = "";
    build(body);
    $("modalOk").textContent = okLabel || "确定";
    modalOk = onOk;
    $("modal").classList.remove("hidden");
    var first = body.querySelector("input, select");
    if (first) setTimeout(function () { first.focus(); }, 60);
  }

  function closeModal() {
    $("modal").classList.add("hidden");
    modalOk = null;
  }

  $("modalCancel").addEventListener("click", closeModal);
  $("modal").addEventListener("click", function (e) {
    if (e.target === this) closeModal();
  });
  $("modalOk").addEventListener("click", function () {
    if (modalOk) modalOk();
  });

  function prompt2(title, value, onOk, placeholder) {
    openModal(title, function (body) {
      var input = el("input");
      input.value = value || "";
      input.maxLength = 80;
      input.placeholder = placeholder || "";
      body.appendChild(input);
      input.addEventListener("keydown", function (e) {
        if (e.key === "Enter") { e.preventDefault(); onOk(input.value.trim()); }
      });
    }, function () {
      onOk($("modalBody").querySelector("input").value.trim());
    });
  }

  function trackMenu(t) {
    openModal(t.title, function (body) {
      var box = el("div");
      box.style.display = "grid";
      box.style.gap = "8px";

      var add = el("button", "btn ghost", "添加到歌单");
      add.addEventListener("click", function () { closeModal(); addToPlaylist(t); });

      var ren = el("button", "btn ghost", "重命名");
      ren.addEventListener("click", function () {
        closeModal();
        prompt2("重命名", t.title, function (name) {
          if (!name) return;
          api("/api/tracks/" + t.id, { method: "PATCH", body: { title: name } })
            .then(function () { closeModal(); loadTracks(); });
        });
      });

      var dl = el("button", "btn ghost", "下载");
      dl.addEventListener("click", function () {
        window.location.href = "/api/tracks/" + t.id + "/stream?download=1";
      });

      var del = el("button", "btn ghost danger", "删除");
      del.addEventListener("click", function () {
        closeModal();
        if (!confirm("确定删除《" + t.title + "》？")) return;
        api("/api/tracks/" + t.id, { method: "DELETE" })
          .then(function () { toast("已删除"); loadTracks(); refreshQuota(); });
      });

      [add, ren, dl, del].forEach(function (b) { box.appendChild(b); });
      body.appendChild(box);
    }, function () { closeModal(); }, "关闭");
  }

  function addToPlaylist(t) {
    if (!state.playlists.length) {
      prompt2("新建歌单", "", function (name) {
        if (!name) return;
        api("/api/playlists", { method: "POST", body: { name: name } })
          .then(function (res) {
            closeModal();
            return api("/api/playlists/" + res.playlist.id + "/items",
                       { method: "POST", body: { track_id: t.id } });
          })
          .then(function () { toast("已添加"); loadPlaylists(); });
      });
      return;
    }
    openModal("添加到歌单", function (body) {
      var box = el("div");
      box.style.display = "grid";
      box.style.gap = "6px";
      state.playlists.forEach(function (pl) {
        var b = el("button", "btn ghost", pl.name);
        b.addEventListener("click", function () {
          api("/api/playlists/" + pl.id + "/items", { method: "POST", body: { track_id: t.id } })
            .then(function () {
              closeModal();
              toast("已添加到「" + pl.name + "」");
              loadPlaylists();
              if (state.view.type === "playlist") loadTracks();
            });
        });
        box.appendChild(b);
      });
      body.appendChild(box);
    }, function () { closeModal(); }, "关闭");
  }

  $("newPlaylist").addEventListener("click", function () {
    prompt2("新建歌单", "", function (name) {
      if (!name) return;
      api("/api/playlists", { method: "POST", body: { name: name } })
        .then(function () { closeModal(); loadPlaylists(); });
    }, "例如：深夜循环");
  });

  // ------------------------------------------------------------- menu

  $("userBtn").addEventListener("click", function (e) {
    e.stopPropagation();
    $("userMenu").classList.toggle("hidden");
  });
  document.addEventListener("click", function () {
    $("userMenu").classList.add("hidden");
  });

  $("userMenu").addEventListener("click", function (e) {
    var btn = e.target.closest("button");
    if (!btn) return;
    var act = btn.dataset.act;
    this.classList.add("hidden");
    if (act === "logout") {
      api("/api/auth/logout", { method: "POST" }).catch(function () {})
        .then(function () { signOutLocal(); });
    } else if (act === "admin") {
      showAdmin();
    } else if (act === "password") {
      openModal("修改密码", function (body) {
        var oldI = el("input"); oldI.type = "password"; oldI.placeholder = "当前密码";
        var newI = el("input"); newI.type = "password"; newI.placeholder = "新密码（至少 8 位）";
        body.appendChild(oldI); body.appendChild(newI);
      }, function () {
        var inputs = $("modalBody").querySelectorAll("input");
        api("/api/me/password", {
          method: "POST",
          body: { old_password: inputs[0].value, new_password: inputs[1].value }
        }).then(function () {
          closeModal();
          toast("密码已更新，其他设备已退出");
        }).catch(function (err) { toast(err.message, true); });
      });
    } else if (act === "sessions") {
      api("/api/me/sessions").then(function (data) {
        openModal("登录设备", function (body) {
          data.sessions.forEach(function (s) {
            var row = el("div", "session-row");
            var left = el("div");
            left.appendChild(el("div", null, (s.current ? "当前设备 · " : "") + (s.ip || "-")));
            var ua = (s.ua || "未知客户端");
            left.appendChild(el("div", "muted", ua.length > 42 ? ua.slice(0, 42) + "…" : ua));
            row.appendChild(left);
            if (!s.current) {
              var out = el("button", "btn ghost danger", "下线");
              out.style.padding = "4px 10px";
              out.addEventListener("click", function () {
                api("/api/me/sessions/" + s.id, { method: "DELETE" }).then(function () {
                  row.remove();
                });
              });
              row.appendChild(out);
            }
            body.appendChild(row);
          });
        }, function () { closeModal(); }, "关闭");
      });
    }
  });

  // ------------------------------------------------------------- admin

  function showAdmin() {
    $("adminPage").classList.remove("hidden");
    $("adminSub").textContent = "加载中…";
    loadAdmin();
  }

  function hideAdmin() {
    $("adminPage").classList.add("hidden");
  }

  function statCard(label, value, hint) {
    var box = el("div", "stat-card");
    box.appendChild(el("span", "stat-label", label));
    box.appendChild(el("strong", "stat-value", value));
    if (hint) box.appendChild(el("span", "stat-hint muted", hint));
    return box;
  }

  function modeText(mode) {
    if (mode === "open") return "开放注册";
    if (mode === "invite") return "邀请制";
    return "已关闭注册";
  }

  function loadAdmin() {
    Promise.all([
      api("/api/admin/overview"),
      api("/api/admin/users"),
      api("/api/admin/audit?limit=60")
    ]).then(function (res) {
      renderStats(res[0]);
      renderAdminUsers(res[1].users);
      renderAudit(res[2].entries);
    }).catch(function (err) {
      $("adminSub").textContent = err.message;
      toast(err.message, true);
    });
  }

  function renderStats(o) {
    var box = $("adminStats");
    box.textContent = "";
    box.appendChild(statCard("账号", o.users + " / " + o.users_max, modeText(o.register_mode)));
    box.appendChild(statCard("曲目", o.tracks + " 首", "在线会话 " + o.sessions));
    box.appendChild(statCard("已用空间", fmtSize(o.bytes_used), "文件实际 " + fmtSize(o.bytes_files)));
    box.appendChild(statCard("磁盘剩余", fmtSize(o.disk_free), "默认配额 " + fmtSize(o.quota_default)));
    $("adminSub").textContent = "共 " + o.users + " 个账号 · " + modeText(o.register_mode);
  }

  function renderAdminUsers(users) {
    var body = $("adminUsers");
    body.textContent = "";
    if (!users.length) {
      var tr = el("tr");
      var td = el("td", "muted", "还没有账号");
      td.colSpan = 6;
      tr.appendChild(td);
      body.appendChild(tr);
      return;
    }
    var me = state.user ? state.user.id : null;

    users.forEach(function (u) {
      var tr = el("tr", u.disabled ? "row-off" : "");

      var name = el("td", "cell-name");
      name.appendChild(el("strong", null, u.username));
      if (u.is_admin) name.appendChild(el("span", "badge", "管理员"));
      if (u.id === me) name.appendChild(el("span", "badge quiet", "我"));
      tr.appendChild(name);

      var usage = el("td", "cell-usage");
      var pct = u.quota_bytes ? Math.min(100, u.used_bytes / u.quota_bytes * 100) : 0;
      var bar = el("div", "mini-bar");
      var fill = el("i");
      fill.style.width = pct.toFixed(1) + "%";
      if (pct >= 90) fill.className = "hot";
      bar.appendChild(fill);
      usage.appendChild(bar);
      usage.appendChild(el("span", "muted",
        fmtSize(u.used_bytes) + " / " + fmtSize(u.quota_bytes)));
      tr.appendChild(usage);

      tr.appendChild(el("td", "num", String(u.track_count)));
      tr.appendChild(el("td", "muted",
        u.disabled ? "已禁用" : "正常 · " + u.session_count + " 台设备"));
      tr.appendChild(el("td", "muted", fmtDate(u.created_at)));

      var ops = el("td", "ops");
      var q = el("button", "btn mini-btn", "配额");
      q.addEventListener("click", function () { editQuota(u); });
      var p = el("button", "btn mini-btn", "密码");
      p.addEventListener("click", function () { resetPassword(u); });
      var d = el("button", "btn mini-btn", u.disabled ? "启用" : "禁用");
      d.addEventListener("click", function () { toggleDisabled(u); });
      var x = el("button", "btn mini-btn danger", "删除");
      x.addEventListener("click", function () { removeUser(u); });
      ops.appendChild(q);
      ops.appendChild(p);
      ops.appendChild(d);
      ops.appendChild(x);
      tr.appendChild(ops);

      body.appendChild(tr);
    });
  }

  function patchUser(u, body, okText) {
    api("/api/admin/users/" + u.id, { method: "PATCH", body: body })
      .then(function () { toast(okText); loadAdmin(); })
      .catch(function (err) { toast(err.message, true); });
  }

  function editQuota(u) {
    prompt2("「" + u.username + "」的配额（MB）",
      String(Math.round(u.quota_bytes / 1048576)), function (v) {
        if (!v) return;
        closeModal();
        patchUser(u, { quota_mb: Number(v) }, "配额已更新");
      }, "100 - 131072");
  }

  function resetPassword(u) {
    prompt2("给「" + u.username + "」设置新密码", "", function (v) {
      if (!v) return;
      closeModal();
      patchUser(u, { password: v }, "密码已重置，该账号已全部下线");
    }, "至少 8 位");
  }

  function toggleDisabled(u) {
    patchUser(u, { disabled: !u.disabled },
      u.disabled ? "账号已启用" : "账号已禁用，设备已下线");
  }

  function removeUser(u) {
    openModal("删除账号「" + u.username + "」", function (body) {
      body.appendChild(el("p", "muted",
        "该账号的 " + u.track_count + " 首歌曲、歌单和登录状态会一起删除，无法恢复。"));
      body.appendChild(el("p", "muted", "输入用户名确认："));
      var i = el("input");
      i.placeholder = u.username;
      i.maxLength = 32;
      body.appendChild(i);
    }, function () {
      var v = $("modalBody").querySelector("input").value.trim();
      if (v !== u.username) {
        toast("用户名不一致，未删除", true);
        return;
      }
      api("/api/admin/users/" + u.id, { method: "DELETE" })
        .then(function () {
          closeModal();
          toast("账号已删除");
          loadAdmin();
        })
        .catch(function (err) { toast(err.message, true); });
    }, "删除");
  }

  function renderAudit(entries) {
    var box = $("adminAudit");
    box.textContent = "";
    if (!entries.length) {
      box.appendChild(el("p", "muted", "暂无记录"));
      return;
    }
    entries.forEach(function (e) {
      var row = el("div", "audit-row");
      row.appendChild(el("span", "audit-time",
        new Date(e.ts * 1000).toLocaleString()));
      row.appendChild(el("span", "audit-ip", e.ip || "-"));
      row.appendChild(el("span", "audit-act", e.action));
      row.appendChild(el("span", "audit-detail muted", e.detail || ""));
      box.appendChild(row);
    });
  }

  $("adminRefresh").addEventListener("click", function () {
    $("adminSub").textContent = "刷新中…";
    loadAdmin();
  });
  $("adminBack").addEventListener("click", hideAdmin);

  // ------------------------------------------------------------- nav

  document.querySelector(".sidebar").addEventListener("click", function (e) {
    var nav = e.target.closest(".nav");
    if (!nav) return;
    setView({
      type: nav.dataset.view,
      id: null,
      name: nav.dataset.view === "fav" ? "我的收藏" : "全部音乐"
    });
  });

  var searchTimer = null;
  $("search").addEventListener("input", function () {
    var v = this.value.trim();
    clearTimeout(searchTimer);
    searchTimer = setTimeout(function () {
      state.search = v;
      if (state.view.type === "playlist") {
        state.view = { type: "all", id: null, name: "全部音乐" };
      }
      loadTracks();
    }, 300);
  });

  // ------------------------------------------------------------- boot

  function boot() {
    showApp();
    paintQuota();
    loadPlaylists();
    loadTracks().then(refreshQuota);
  }

  if (token) {
    api("/api/me").then(function (data) {
      state.user = data.user;
      boot();
    }).catch(function () {
      signOutLocal();
    });
  } else {
    showAuth();
  }
})();
