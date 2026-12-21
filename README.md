# OpenCode for Android

把 OpenCode 通过 PRoot + Alpine 跑在 Android 上的独立 App（无需 Termux / root）。
界面是 WebView，直接打开本机 `http://127.0.0.1:4096`。

## 两个 APK

| 文件 | 包名 | 说明 |
|---|---|---|
| `opencode-android.apk` | `com.u4plus.opencode` | 轻量版：首次启动下载 opencode（约 121 MB） |
| `opencode-android-full.apk` | `com.u4plus.opencode.full` | 内置版：APK 约 125 MB，装上即用 |

## 首次启动流程

1. 引导页设定服务密码。页面明确提醒：**本密码仅在此处可设置，设置完成后不可更改
   （没有提供别的更改方式，除非使用终端改）**。
2. 解压 PRoot + Alpine rootfs（轻量版会先下载 opencode），然后以
   `OPENCODE_PASSWORD=<密码>` 启动 `opencode serve --hostname 0.0.0.0 --port 4096`。
3. 启动期间显示「启动中」界面；**超过 40 秒未就绪或启动失败** 时弹出选项：
   **重置容器** 或 **打开终端**。
4. 就绪后进入 WebView，自动注入 Basic 凭据（用户名 `opencode`，密码为引导页所设）。
   顶栏的「远程访问」显示局域网地址与密码；「终端」可打开容器 shell 排查问题。

## 迭代更新

- **应用自身更新**：CI 每次构建把 `versionCode` 设为 GitHub Actions 的 run number，版本号形如
  `0.1.<run>`，并写入 nightly release 的说明（`build: <run>` / `version: ...`）。
  App 启动进入主界面后会自动检查一次（每 6 小时最多一次），顶栏也有「更新」按钮手动检查。
  发现更新的 `build` 后弹窗确认，下载对应 flavor 的 APK（走 `gh-proxy.org`，失败自动回退直连），
  校验包名和版本号后交给系统安装器（首次需允许「安装未知应用」）。同一签名覆盖安装，
  容器与密码保留；lite 更新为 `opencode-android.apk`，full 更新为 `opencode-android-full.apk`。
- **OpenCode 二进制更新**：`Installer.OPENCODE_VERSION`（当前 `v2.6.6`）对应已安装二进制的
  版本标记 `files/opencode.version`。发新版 opencode 时改这个常量和下载 URL 即可：
  lite 下次启动发现标记不一致会重新下载（按版本命名缓存文件），full 会从新 APK 的
  `assets/opencode.tgz` 重新解压覆盖；不需要重置容器。

## 构建

CI（GitHub Actions）在每次推送 `main` 时发布 nightly。本地构建：

```sh
bash scripts/fetch-assets.sh all
gradle :app:assembleLiteRelease :app:assembleFullRelease
```
