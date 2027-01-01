# 本 Fork 的个性化说明

本仓库是基于 [ccch1mneyyy/dsh-go](https://github.com/ccch1mneyyy/dsh-go) 的个人 Fork：

**https://github.com/Escape-from-life/dsh-Go**

上游作者、社区链接与 AGPL-3.0 许可署名保持原样；以下是本 Fork 相对上游新增或调整的内容。

当前已合并上游 **v2.4.0**（上游基础版本 `2.4.0+1`）并保留以下个性化修改。

## 个性化修改

- **区域截图到待发送附件**
  - Android：新增区域选择并填入聊天待发送附件；优先抓取当前全屏应用的任务图层——全屏时抓 DSH Go 自身，ColorOS 小窗时通过 root `app_process` 调 `OplusWindowManager.getScreenshot(OplusScreenShotOptions.mTasks)` 抓底层可见全屏任务，忽略所有 FlexibleTask 小窗及系统小窗标题栏（需要 root，并在 `proguard-rules.pro` 保留 `RegionCaptureRootHelper` 入口）；Oplus 任务抓帧不可用时回退 `screencap`（仅小窗时临时隐藏自身窗口）再回退单帧 MediaProjection；ColorOS 小窗下选区使用全屏覆盖层（无障碍覆盖层不可用时通过 root 授予悬浮窗权限），Activity 作为回退。
  - Windows：桌面端新增区域截图并接入聊天输入区。
- **按模型设置请求超时**
  - 自定义渠道模型设置页和订阅模型覆盖页新增「连接与超时 → 请求超时（秒）」。
  - 写入模型条目的 `timeoutMs` 与 `streamIdleTimeoutMs`；留空跟随渠道/引擎默认值，适合加载较慢的本地模型。
  - 随 APK 打包的 DSH `pi-ai` 运行时补丁在每次请求时按模型优先使用这两个值，避免模型加载期间过早超时重试。
- **应用内 APK 更新改为指向自己的仓库**
  - 默认只检查本仓库的 GitHub Releases，不再默认查询原作者的 `dl.chimneys.ai` / `go.chimneys.ai` 更新源。
  - 更新元数据端点：`https://api.github.com/repos/Escape-from-life/dsh-Go/releases/latest` 与 `https://github.com/Escape-from-life/dsh-Go/releases/latest/download/update.json`。
  - 发布页：`https://github.com/Escape-from-life/dsh-Go/releases/latest`。
  - GitHub 公共加速镜像仅作为下载/读取兜底，仍校验 SHA-256 与 APK 签名。
  - 首次启动「官方渠道」页的仓库与发布页入口、星标提示、鲸岛仓库链接、`tooling/release_assets.py` 与发布脚本的默认仓库地址同步指向本 Fork。
- **运行时构建依赖适配**
  - 上游 v2.4.0 固定的 Termux `proot` `5.1.107.106` 包已从仓库下架（404），本 Fork 将 `runtime/build-runtime.sh` 的 proot 固定版本更新为 `5.1.107.107`，并同步更新 aarch64/x86_64 deb 与源码包的 SHA-256；合并后的 Android 运行时补丁链与 `runtime/patches/pins.json` 已重新记录，包含本 Fork 的模型级超时补丁。

## 如何发布自己的 APK 更新

1. 在 GitHub 本仓库打开 **Releases → Draft a new release**。
2. 创建以 `v` 开头的标签（例如 `v2.4.0`）并填写更新说明。
3. 上传用本机 release keystore 签名的 `arm64` APK（资产名保持 `dsh-go-<版本>-arm64.apk` 格式）；可同时上传 `SHA256SUMS`，或使用 `tooling/release_assets.py` 生成 `update.json` 一并上传。
4. 发布 Release 后，已安装的 App 再检查更新会查询本仓库的 `releases/latest`。

> 当前 Fork 已发布 `v2.4.0` Release（含 `dsh-go-2.4.0-arm64.apk`、`SHA256SUMS` 与 `update.json`），历史 `v2.3.3` Release 保留。后续版本按上述步骤发布；更新检查只做检测，不会自动把构建产物上传到仓库。

APK 必须使用与已安装版本一致的签名密钥；若使用不同签名，应用内更新会提示签名不一致。本机开发签名和 `key.properties` 均不进入 Git。

## 自动同步上游

`.github/workflows/sync-upstream.yml` 每 6 小时（UTC 00:27 / 06:27 / 12:27 / 18:27，即北京时间 08:27 / 14:27 / 20:27 / 02:27）检查一次 `ccch1mneyyy/dsh-go` 的 `main`，也可以在 GitHub Actions 页面手动运行 `Sync upstream`：

- 上游没有新提交时直接结束。
- 上游有新提交且能和本 Fork 的修改无冲突合并时，自动创建 merge commit 并推送到本仓库 `main`，保留双方历史，不使用 force push。
- 发生冲突时不推送任何改动，失败本次运行，并创建一个 `Upstream sync conflict` Issue，附上冲突文件和本地合并步骤；已有同类开启 Issue 时不重复创建。

自动推送使用仓库自带的 `GITHUB_TOKEN`，不会触发其他依赖 push 的 Actions（例如完整 CI 或发布流程）；如果需要在同步后自动跑这些流程，可改为使用有 `contents: write` 权限的 Personal Access Token secret。Fork 的 Actions 需处于启用状态。

## 上游与基础设施说明

原作者的主站、论坛、插件市场、内测通道与 R2 下载桶仍是上游服务，本 Fork 不冒充其官方渠道；原仓库的完整发布脚本仍保留在 `docs/release.md` 与 `services/share-worker/` 供参考。
