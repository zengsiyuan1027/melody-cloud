# Melody Desktop

Windows 桌面客户端，与服务端、Android 补丁层共用同一套账号和数据。

## 为什么是 Electron

目标系统里包含 Windows 7（SP1）。新版 Electron 从 23 开始不再支持 Win7，
22.3.27 是最后一个能跑在 Win7 上、且仍提供 32 位构建的版本。Win10 / Win11
的 32 位与 64 位系统都能直接运行。

界面用 HTML + CSS 渲染，启动后是一个独立窗口，不依赖浏览器；媒体请求由主
进程统一注入 `Authorization` 头，所以 `<audio>` 和 `<a download>` 这种无法
自定义请求头的元素也能直接访问需要鉴权的接口。

## 目录

```
desktop/
├── main.js          主进程：窗口、鉴权头注入、保存对话框
├── preload.js       contextBridge 暴露的最小接口
├── ui/
│   ├── index.html   结构
│   ├── style.css    M3 深色主题
│   ├── app.js       全部业务逻辑（登录/曲库/播放/上传/卡密/管理）
│   └── icon.png     窗口图标
└── build.sh         一键打包成免安装目录
```

## 本地运行

```bash
# 需要 Node 16+ 与任意 Electron 22 运行时
npx electron@22.3.27 .
```

## 打包 Windows 版

```bash
bash build.sh            # 产物在 dist/ 下
```

脚本会从 npmmirror 下载 `electron-v22.3.27-win32-ia32.zip`，解压后把本目录
的 `package.json / main.js / preload.js / ui` 放进 `resources/app`，并把
`electron.exe` 改名为 `Melody.exe`。

想换掉 exe 的图标和版本信息，在 Windows 上执行：

```bat
rcedit Melody.exe --set-icon ui\icon.ico ^
  --set-version-string ProductName "Melody" ^
  --set-file-version "1.0.0.0"
```

## 指向自己的服务器

`ui/app.js` 顶部有一行 Base64 常量：

```js
const DEFAULT_ORIGIN = atob('aHR0cHM6Ly9tdXNpYy5leGFtcGxlLmNvbQ==');
```

仓库里放的是 `https://music.example.com` 的占位符。换成自己的地址：

```bash
printf 'https://your.domain' | base64
```

把结果替换进去即可。登录页的「服务器」输入框也能临时改，改过之后会存在
`localStorage`，下次启动直接生效。

## 已知边界

- 上传并发为 1，进度按单个文件显示；拖拽多个文件会排队。
- 播放队列就是当前列表顺序，切换筛选条件后队列会重建。
- 字幕（CC）只在服务端对视频开放，音频文件没有字幕入口。
- 不读取本地曲库，所有内容都在云端；这是与手机端的唯一功能差异。
