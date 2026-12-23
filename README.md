# OpenCode for Android

把 OpenCode（当前内置 `v2.6.7`）通过 PRoot + Alpine 跑在 Android 上的独立 App（无需 Termux / root）。
界面采用 Material Design 3 风格，核心仍是 WebView，直接打开本机 `http://127.0.0.1:4096`。
原生外壳会自动检测 OpenCode 页面的主题配色（背景、卡片、文字、强调色与深浅模式），
并动态同步顶部栏、标签页、终端按键栏和原生页面；首次运行使用中性的蓝灰配色。

## 两个 APK

| 文件 | 包名 | 说明 |
|---|---|---|
| `opencode-android.apk` | `com.u4plus.opencode` | 轻量版：首次启动下载 opencode（约 121 MB，支持断点续传） |
| `opencode-android-full.apk` | `com.u4plus.opencode.full` | 内置版：APK 约 125 MB，装上即用 |

> **签名说明**：自 `v0.2.0` 起项目改用新的私有发布签名密钥（不再把 keystore 和密码提交到公开仓库）。
> 如果你装过旧的 `v0.1.0`，系统不允许新旧签名覆盖安装，请先卸载旧版再安装新版；
> `/sdcard` 里的项目文件不会受影响。

## 首次启动流程

1. App 启动时自动检查存储权限，缺少时会申请（拒绝后可在权限页重新申请或打开系统设置）。
2. 引导页设定服务密码（账号固定为 `opencode`；忘记密码只能重置容器或在终端修改）。
   点击「设置密码并启动」后会**询问工作区位置**：使用默认 `/sdcard/opencode`，或输入 `/sdcard` 下的自定义文件夹
   （目录不存在会自动创建，之后可在设置中更改）。
3. 解压 PRoot + Alpine rootfs（轻量版会先下载 opencode，带断点续传和 SHA-256 校验），然后以
   `OPENCODE_PASSWORD=<密码>` 启动 `opencode serve --hostname 0.0.0.0 --port 4096`。
   服务运行时使用前台服务通知保持后台存活。
4. 启动期间显示「启动中」界面；**超过 40 秒未就绪或启动失败** 时弹出选项：
   **重置容器** 或 **打开终端**。
5. 就绪后进入极简浏览器外壳：左侧 `+` 是主页/快捷方式/地址栏，中间是标签页
   （OpenCode 本地页固定保留，最多 4 个标签），右侧 `⋯` 菜单里有后退/前进/刷新/
   主页/输入网址/下载链接/在系统浏览器打开/检查更新/远程访问/**设置**/终端。
   「设置」可修改服务密码并重启服务、仅重启 OpenCode 服务（不动容器数据）、更改工作区位置，
   或重置容器（删除 Alpine 与 OpenCode 二进制并初始化为全新环境；密码和当前工作区文件夹保留）。
   设置页的凭据卡片只展示脱敏密码，点击仅复制密码；`⋯ → 远程访问` 只显示地址。
6. 快捷方式：OpenCode 本地服务、opencode.ai 控制台（`https://opencode.ai/console/workspace`）、GitHub。
7. 容器工作目录为所选工作区（默认 `/sdcard/opencode/`，容器内为 `/sdcard/opencode` 或对应的
   `/sdcard/<相对路径>`）；二进制还链接到容器内 `/usr/local/bin/opencode`，终端里可直接运行 `opencode`。
   打开终端不会停止正在运行的服务，返回时若服务健康会直接回到页面。在 OpenCode 页面选择
   「在系统浏览器打开」会打开带密码参数的 `http://127.0.0.1:4096/?password=密码`，而不是当前内部路由。

## 下载器

- 在网页内点击下载链接（或 `⋯ → 下载链接` 粘贴直链）时，如果设备安装了 1DM / 1DM+ / ADM / ADM Pro，
  会弹窗选择「内置下载器」或对应外部下载器；没有外部下载器时直接使用内置下载器。
- 内置下载器保存到 `/sdcard/Download/`，支持重名自动编号、断点续传重试、进度显示，
  完成后可直接点击「打开」（通过 FileProvider 授权）。
- 外部下载器通过 `ACTION_SEND text/plain` 交给对应 App（回退 `ACTION_VIEW`）。

## 迭代更新

- **应用自身更新**：CI 每次构建把 `versionCode` 设为 GitHub Actions 的 run number，
  版本名优先取自 release 的 `tag_name`（如 `v0.2.0` → `0.2.0`），并写入 release 说明：
  `build: <run>`、`version: ...`、`sha256-lite: <sha256>`、`sha256-full: <sha256>`。
  App 启动进入主界面后会自动检查一次（每 6 小时最多一次），`⋯` 菜单里的「检查更新」可手动检查。
  更新检查**只请求 `releases/latest`**（即最新正式稳定版，nightly 等预发布版不会被检查），
  且 API 请求与 APK 下载**全程只走 `gh-proxy.org`**，不直连 GitHub、无直连回退。
  发现更新后弹窗显示当前/新版本版本名与 build，确认后下载对应 flavor 的 APK；
  下载支持 Range 断点续传、失败重试并保留 `.part`，完成后校验 release 说明里的 APK SHA-256、
  包名、版本号和签名证书（与已安装 App 一致）再交给系统安装器。
  首次需允许「安装未知应用」，允许后返回 App 会**自动继续安装**。
  同一签名覆盖安装，容器与密码保留；lite 更新为 `opencode-android.apk`，full 更新为 `opencode-android-full.apk`。
- **OpenCode 二进制更新**：`Installer.OPENCODE_VERSION`（当前 `v2.6.7`，来自
  `anomalyco/opencode` 的 `opencode-linux-arm64-musl.tar.gz`）对应已安装二进制的
  版本标记 `files/opencode.version`。下载后会校验 SHA-256
  （`5395ecbc685f6ead39d783c8fbb9cbdd0fbbd09b6435283e1ca7cb15f96074cc`），
  不匹配则拒绝使用；发新版 opencode 时改版本、URL 和 SHA-256 即可：
  lite 下次启动发现标记不一致会重新下载（按版本命名缓存文件，同样校验 SHA-256，支持断点续传），
  full 会从新 APK 的 `assets/opencode.tgz` 重新解压覆盖；不需要重置容器。

## 构建

CI（GitHub Actions）在每次推送 `main` 时发布 nightly，推送 `v*` tag 时发布 latest 稳定版。
工作流会缓存 `.cache` 与 `app/src/full/assets/opencode.tgz`，并通过仓库 Secrets
（`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`）注入签名密钥，
仓库内不包含任何 keystore 或密码。本地构建：

```sh
bash scripts/fetch-assets.sh all
export KEYSTORE_FILE=keystore/opencode.jks
export KEYSTORE_PASSWORD=...
export KEY_ALIAS=...
export KEY_PASSWORD=...
gradle :app:assembleLiteRelease :app:assembleFullRelease
```

本地签名文件放在已被 `.gitignore` 忽略的 `keystore/` 目录，不要提交到仓库。
