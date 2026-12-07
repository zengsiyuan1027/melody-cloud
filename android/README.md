# Android 客户端补丁层

这里只有**补丁层**的 Java 源码：云账号、上传/下载、卡密、更新检查，以及一套自绘的 Material 3 组件。原播放器的资源、第三方库和签名密钥都不在仓库里。

## 它是什么

宿主是一个已有的音乐播放器 APK。补丁层以**新增 dex** 的方式注入：

```
base14/            apktool 解包后的宿主工程（自备）
  └── apktool.yml  版本号在这里改
src/app/           本仓库的 Java 源码 → 编译成 classes5.dex
build/stub/        宿主的编译期桩（自备，仅用于 javac 通过）
```

运行时由宿主的入口加载这些类，所以补丁层不含 `MainActivity`，也不改宿主的布局文件。

## 构建前提

| 需要 | 说明 |
| --- | --- |
| 宿主 APK | 你自己拥有合法使用权的安装包 |
| `base14/` | `apktool d -f app.apk -o base14` 的结果 |
| `build/stub/` | 宿主类的桩，供 `javac` 解析 |
| `tools/bt/android-14/` | Android build-tools：`d8`、`zipalign`、`apksigner` |
| `tools/android-13/android.jar` | 编译用的 `android.jar` |
| `tools/apktool.jar` | 重新打包用 |
| `jks/release.jks` | 你自己的签名密钥，**不要提交** |

目录按上面的路径摆好，或者用环境变量覆盖（见 `build/make.sh` 头部）。

## 构建

```bash
export MC_KS_PASS='你的 keystore 口令'
bash build/make.sh
# 产物：dist/Melody_<version>_MV.apk
```

脚本做的事：`javac` → `d8` 生成 `classes5.dex` → `apktool b` 重打包 → 塞入新 dex → `zipalign` → `apksigner` 签名。

版本号在 `base14/apktool.yml` 的 `versionCode` / `versionName`，每次发包前递增。

## 发布

```bash
export MC_HOST=root@your-server
export MC_SSH_KEY=~/.ssh/id_ed25519
export MC_DOMAIN=https://music.example.com

SKIP_BUILD=1 bash build/release.sh "更新说明"
```

详见 [../docs/DEPLOY.md](../docs/DEPLOY.md) 的第 9 节。

## 内置地址

`cloud/Cloud.java` 里的 `DEFAULT_SERVER` 是 base64 编码的服务端地址，仓库里是占位符：

```java
public static final String DEFAULT_SERVER = baked(
        "aHR0cHM6Ly9tdXNpYy5leGFtcGxlLmNvbQ==");   // https://music.example.com
```

改成你自己的地址（base64 编码，不要带换行），重新构建即可。用户也可以在设置里手动填写，`DEFAULT_SERVER` 只是默认值。

同理 `CARD_SHOP` 是卡密售卖页的地址，留空则不显示「前往卡网」按钮。

## 代码结构

```
cloud/
  Cloud.java            账号与端点存储
  CloudApi.java         HTTP 客户端（含 ApiException.code）
  CardApi.java          卡密接口
  CloudActivity.java    云盘主界面（上传、播放、配额状态）
  CardActivity.java     卡密管理（列表、多选、批量销毁、批次筛选）
  UploadPickActivity.java  从本地曲库多选上传，去重 + 字幕
  CloudSync.java        增量同步
  LibrarySync.java      曲库索引
  AdminActivity.java    管理后台（原生实现）
  AdminWebActivity.java 管理后台（WebView 版）
mv/     播放器与歌词
video/  MV 播放
ui/     自绘 Material 3 组件（按钮、弹窗、下拉、色板）
update/ 应用内更新
settings/ 设置页
```

## 许可

补丁层代码以 MIT 发布。宿主应用及其资源不属于本仓库，请自行确保你有权修改与分发。
