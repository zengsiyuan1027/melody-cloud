# Melody Desktop

Windows 桌面客户端，与服务端、Android 补丁层共用同一套账号和数据。

## 为什么是 Electron

目标系统里包含 Windows 7（SP1）。新版 Electron 从 23 开始不再支持 Win7，
22.3.27 是最后一个能跑在 Win7 上、且仍提供 32 位构建的版本。Win10 / Win11
的 32 位与 64 位系统都能直接运行同一个安装包。

界面用 HTML + CSS 渲染，启动后是一个独立窗口，不依赖浏览器；媒体请求由主
进程统一注入 `Authorization` 头，所以 `<audio>` 和 `<a download>` 这种无法
自定义请求头的元素也能直接访问需要鉴权的接口。

## 目录

```
desktop/
├── main.js          主进程：窗口、鉴权头注入、保存对话框、更新下载
├── preload.js       contextBridge 暴露的最小接口
├── installer.nsi    NSIS 安装脚本（安装、覆盖升级、卸载）
├── ui/
│   ├── index.html   结构
│   ├── style.css    M3 深色主题
│   ├── app.js       全部业务逻辑（登录/曲库/播放/上传/卡密/管理/更新）
│   └── icon.png     窗口图标（打包时由它生成 icon.ico）
└── build.sh         组装运行时 + 调 makensis 产出安装包
```

## 本地运行

```bash
# 需要 Node 16+ 与任意 Electron 22 运行时
npx electron@22.3.27 .
```

## 打包

```bash
bash build.sh                    # build/app + out/Melody-Setup-<version>.exe
SKIP_INSTALLER=1 bash build.sh   # 只要免安装目录

# 打出能直接用的安装包：把默认服务器写进产物
MC_ORIGIN=https://your.domain bash build.sh
```

脚本做四件事：

1. 下载 `electron-v22.3.27-win32-ia32.zip`（默认走 npmmirror 镜像），解压到
   `build/app`，把 `electron.exe` 改名为 `Melody.exe`；
2. 把 `package.json / main.js / preload.js / ui` 放进 `build/app/resources/app`；
3. 如果给了 `MC_ORIGIN`，只改**产物**里的默认地址（源码保持占位符，不污染仓库）；
4. 调 `makensis` 生成 `out/Melody-Setup-<version>.exe`。

`MC_ORIGIN` 不传时，装出来的客户端登录页预填 `https://music.example.com`，
必须手填服务器才能登录。发给自己人用的包一定要传。
`MC_SHOP` 可选，用来替换设置页「购买卡密」的链接。

`makensis` 来自 `apt install nsis`（Linux）或 [nsis.sourceforge.io](https://nsis.sourceforge.io)。
没有它时脚本只产出免安装目录，不会报错。

想换掉 exe 的图标和版本信息（NSIS 安装包本身已经带图标和版本资源），在
Windows 上用 rcedit：

```bat
rcedit Melody.exe --set-icon ui\icon.ico ^
  --set-version-string ProductName "Melody" ^
  --set-file-version "1.0.0.0"
```

## 安装包做了什么

- 装到 `%ProgramFiles%\Melody`（32 位系统为 `Program Files`，64 位为
  `Program Files (x86)`），需要一次 UAC 确认；
- 创建开始菜单与桌面快捷方式，注册到「应用和功能」，卸载信息写在
  `HKLM\Software\Microsoft\Windows\CurrentVersion\Uninstall\Melody`；
- **覆盖安装**：安装前先 `taskkill /IM Melody.exe`，再原地替换文件，版本号
  与安装路径都会被继承；用户配置在 `%APPDATA%\Melody`，不在安装目录里，所以
  升级不会丢登录状态；
- 卸载时询问是否连 `%APPDATA%\Melody` 一起删除，静默卸载（`/S`）不弹窗、
  保留配置。

## MV（视频）怎么播

曲目表里 `ext` 属于 mp4 / m4v / mov / webm / avi / mkv / wmv 等，或服务端返回
`video/*` 的，双击会打开视频层，用 `<video>` 播放，不再走 `<audio>`——这一点是
必须的：把视频地址塞给 `<audio>` 只会加载元数据，画面和声音都不出来，看起来就
像「MV 播放不了」。

- mp4（H.264/AAC）和 webm（VP8/VP9）由 Electron 自带内核直接解码；
- mkv / avi / wmv 里的编码（HEVC、DivX、VC-1 等）Chromium 解不了，视频层会明确
  提示「用本地播放器打开」，曲目右侧的下载按钮可以取回原文件；
- 播放条、上一首/下一首、进度拖动、音量对视频同样生效；关掉视频层后点播放会
  重新打开。



更新是**手动确认**的，不是静默自动安装：客户端只负责发现、下载、校验，装不装
由用户点。

1. 登录后 2.5 秒，客户端静默请求 `/api/desktop/update?version_code=<当前>`。
   自建服务器可能离线，失败只记一笔，不打扰界面；
2. 「设置 → 关于 → 检查更新」可以手动查；顶栏在有新版时出现「新版本 x.y.z」
   按钮（非阻塞提醒，不弹模态框）；
3. 点开更新卡片，能看到版本号、包大小、更新说明；点「下载并安装」后，安装包
   边下边写到 `%TEMP%\Melody-Setup-<ver>.exe`，过程中显示进度和速度；
4. 下完先比对 `size` 与 `sha256`（服务端发布时登记的值）。大小或哈希不符就删掉
   临时文件并报错，不会把半个包交给安装器；
5. 校验通过才启动安装器，客户端随后退出。安装器会 `taskkill` 旧进程、原地覆盖
   程序文件，`%APPDATA%\Melody` 里的账号和缓存保留，装完可从完成页直接启动；
6. 安装器启动失败（例如被杀软拦下）时客户端**不退出**，把安装包路径显示出来，
   让用户手动双击。

版本比较用整数映射：`major*10000 + minor*100 + patch`，1.0.1 即 10001。客户端和
`publish_desktop.py` 必须用同一套映射，否则会一直提示"有新版本"。

### 发布一个新版本

```bash
# 1. 改版本号（安装包名、程序内版本都以它为准）
sed -i 's/"version": "1.0.1"/"version": "1.0.2"/' desktop/package.json
# 2. 打包
bash desktop/build.sh
# 3. 传到服务器并登记
scp desktop/out/Melody-Setup-1.0.2.exe root@your-host:/tmp/
ssh root@your-host 'cd /opt/melody-cloud && \
  ./venv/bin/python3 scripts/publish_desktop.py \
  /tmp/Melody-Setup-1.0.2.exe 1.0.2 "这一版改了什么"'
```

`publish_desktop.py` 会算 sha256、把文件放进 `data/desktop/`、把记录写进
`desktop_releases`，并把归属改成服务运行用户。旧记录不删：已经收到 1.0.1 提示
的客户端仍然能取到 1.0.1 的文件。

发布后用这两个命令自检：

```bash
curl -s "https://your-domain/api/desktop/update?version_code=10001"   # update 应为 true
curl -s -r 0-99 -o /dev/null -w '%{http_code}\n' \
  "https://your-domain/api/desktop/download/10002"                    # 应返回 206
```

## 指向自己的服务器

推荐在打包时传 `MC_ORIGIN`（见上），源码不用动：

```bash
MC_ORIGIN=https://your.domain bash build.sh
```

仓库里的 `ui/app.js` 顶部保持占位符：

```js
const DEFAULT_ORIGIN = atob('aHR0cHM6Ly9tdXNpYy5leGFtcGxlLmNvbQ==');
```

手工改的话，把 `printf 'https://your.domain' | base64` 的结果替换进去。登录页的
「服务器」输入框也能临时改，改过之后存在 `localStorage`，下次启动直接生效。

从占位符版本升上来的客户端，如果 `localStorage` 里已经存了 `example.com`，新版本
会自动丢弃这个值并回落到内置地址，不需要用户清缓存。

## 更新

客户端**不静默升级**：只检查、提示，下载和安装都由用户点出来。

1. 登录后 2.5 秒，主进程请求 `GET /api/desktop/update?version_code=<当前版本>`；
   网络不通就静默放弃，不打扰用户。
2. 版本号按 `major*10000 + minor*100 + patch` 映射成整数（1.0.1 → 10001），
   服务端只比较整数。**这个映射不能改**，改了所有已安装的客户端都会以为
   自己极旧。
3. 有新版本时顶栏出现「新版本」按钮；点开是版本号、大小、更新说明。
4. 点「下载并安装」→ 下载到 `%TEMP%\Melody-Setup-<ver>.exe` → 校验大小与
   sha256 → 启动 NSIS 安装向导，当前进程退出。安装向导里用户自己点「下一步」。
5. 校验失败或安装程序起不来时，应用保持运行并在弹层里显示原因和文件路径。

「设置 → 关于 → 检查更新」是手动入口，结果直接显示在按钮旁边。

## 发布一个新版本

```bash
# 1. 改版本号
#    desktop/package.json 的 "version"，例如 1.0.1
# 2. 打包
bash build.sh
# 3. 传到服务器
scp out/Melody-Setup-1.0.1.exe root@your-server:/tmp/
# 4. 登记（服务端）
cd /opt/melody-cloud
./venv/bin/python3 scripts/publish_desktop.py \
    /tmp/Melody-Setup-1.0.1.exe 1.0.1 "这一版改了什么"
```

第 4 步会把安装包移到 `data/desktop/`、写入大小与 sha256，并让它成为
`/api/desktop/update` 返回的最新版本。旧版本记录保留，正在升级途中的客户端
仍能拿到自己那一份。加 `--mandatory` 会标记为建议尽快更新。

下载走 `/api/desktop/download/{version_code}`，与 APK 共用限流实现但**按平台
独立计数**：同一台机器下手机包和电脑包互不占用额度。

## 已知边界

- 上传并发为 1，进度按单个文件显示；拖拽多个文件会排队。
- 播放队列就是当前列表顺序，切换筛选条件后队列会重建。
- 字幕（CC）只在服务端对视频开放，音频文件没有字幕入口。
- 不读取本地曲库，所有内容都在云端；这是与手机端的唯一功能差异。
- 自动更新需要服务端可达；离线时只能手动安装新包。
