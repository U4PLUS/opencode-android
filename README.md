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

## 构建

CI（GitHub Actions）在每次推送 `main` 时发布 nightly。本地构建：

```sh
bash scripts/fetch-assets.sh all
gradle :app:assembleLiteRelease :app:assembleFullRelease
```
