# OpenCode for Android

把 OpenCode（当前内置 `v2.6.7`）通过 PRoot + Alpine 跑在 Android 上的独立 App（无需 Termux / root）。
界面是 WebView，直接打开本机 `http://127.0.0.1:4096`，并自带完整中文 Web UI 翻译
（打包在 `app/src/main/assets/i18n/zh.json`，由 App 拦截本地 `/i18n/zh.json` 请求提供）。

## 两个 APK

| 文件 | 包名 | 说明 |
|---|---|---|
| `opencode-android.apk` | `com.u4plus.opencode` | 轻量版：首次启动下载 opencode（约 121 MB） |
| `opencode-android-full.apk` | `com.u4plus.opencode.full` | 内置版：APK 约 125 MB，装上即用 |

## 首次启动流程

1. 引导页设定服务密码（账号固定为 `opencode`；忘记密码只能重置容器或在终端修改）。
2. 解压 PRoot + Alpine rootfs（轻量版会先下载 opencode），然后以
   `OPENCODE_PASSWORD=<密码>` 启动 `opencode serve --hostname 0.0.0.0 --port 4096`。
3. 启动期间显示「启动中」界面；**超过 40 秒未就绪或启动失败** 时弹出选项：
   **重置容器** 或 **打开终端**。
4. 就绪后进入极简浏览器外壳：左侧 `+` 是主页/快捷方式/地址栏，中间是标签页
   （OpenCode 本地页固定保留，最多 4 个标签），右侧 `⋯` 菜单里有后退/前进/刷新/
   主页/输入网址/在系统浏览器打开/检查更新/远程访问/**设置**/终端。
   「设置」可修改服务密码并重启服务、仅重启 OpenCode 服务（不动容器数据）或重置容器
   （删除 Alpine 与 OpenCode 二进制并初始化为全新环境；密码和 `/sdcard/opencode` 保留）。
   设置页的凭据卡片只展示脱敏密码，点击仅复制密码；`⋯ → 远程访问` 只显示地址。
5. 快捷方式：OpenCode 本地服务、opencode.ai 控制台（`https://opencode.ai/console/workspace`）、GitHub。
6. 容器工作目录为 `/sdcard/opencode/`（手机存储里的 `opencode` 文件夹）；二进制还链接到
   容器内 `/usr/local/bin/opencode`，终端里可直接运行 `opencode` 命令。打开终端不会停止
   正在运行的服务，返回时若服务健康会直接回到页面。在 OpenCode 页面选择「在系统浏览器打开」
   会打开带密码参数的 `http://127.0.0.1:4096/?password=密码`，而不是当前内部路由。

## 迭代更新

- **应用自身更新**：CI 每次构建把 `versionCode` 设为 GitHub Actions 的 run number，
  版本号来自 tag（如 `0.1.0`），并写入 release 说明（`build: <run>` / `version: ...`）。
  App 启动进入主界面后会自动检查一次（每 6 小时最多一次），`⋯` 菜单里的「检查更新」可手动检查。
  更新检查**只请求 `releases/latest`**（即最新正式稳定版，nightly 等预发布版不会被检查），
  且 API 请求与 APK 下载**全程只走 `gh-proxy.org`**，不直连 GitHub、无直连回退。
  发现更新后弹窗显示当前/新版本版本名与 build，确认后下载对应 flavor 的 APK，
  校验包名和版本号后交给系统安装器（首次需允许「安装未知应用」）。同一签名覆盖安装，
  容器与密码保留；lite 更新为 `opencode-android.apk`，full 更新为 `opencode-android-full.apk`。
- **OpenCode 二进制更新**：`Installer.OPENCODE_VERSION`（当前 `v2.6.7`，来自
  `anomalyco/opencode` 的 `opencode-linux-arm64-musl.tar.gz`）对应已安装二进制的
  版本标记 `files/opencode.version`。下载后会校验 SHA-256
  （`5395ecbc685f6ead39d783c8fbb9cbdd0fbbd09b6435283e1ca7cb15f96074cc`），
  不匹配则拒绝使用；发新版 opencode 时改版本、URL 和 SHA-256 即可：
  lite 下次启动发现标记不一致会重新下载（按版本命名缓存文件，同样校验 SHA-256），
  full 会从新 APK 的 `assets/opencode.tgz` 重新解压覆盖；不需要重置容器。
- **自带中文 i18n**：以 OpenCode 内置中文 + 社区/插件 locale 为底，补齐缺失条目
  （覆盖 `plugin.context`、`rune.*`、新对话框等），合并为完整扁平 JSON
  放在 `app/src/main/assets/i18n/zh.json`；WebView 对本地 `4096` 端口的
  `/i18n/zh.json` 请求直接返回该资源，无需修改 OpenCode 二进制。

## 构建

CI（GitHub Actions）在每次推送 `main` 时发布 nightly。本地构建：

```sh
bash scripts/fetch-assets.sh all
gradle :app:assembleLiteRelease :app:assembleFullRelease
```
