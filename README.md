# HITA Android 公测分发

本仓库保留 Beta 和 RC 的 [预发布记录](https://github.com/HIT-A/HITA_Android_Beta/releases)、签名 APK、校验文件和 [客户端推荐清单](update.json)。日常开发、问题跟踪与代码评审集中在 [HIT-A/HITA_Android](https://github.com/HIT-A/HITA_Android/tree/beta)，功能 PR 以 `beta` 为目标。开发者无需克隆本仓库。

## 渠道约定

| 内容 | 位置 |
| --- | --- |
| 公测构建源码 | [HITA_Android 的 beta 分支](https://github.com/HIT-A/HITA_Android/tree/beta) |
| 正式发布 | [HITA_Android Releases](https://github.com/HIT-A/HITA_Android/releases)，仅正式版 |
| 公测安装包 | 本仓库的 Pre-release，标签为 `vX.Y.Z-beta.N` 或 `vX.Y.Z-rc.N` |
| 客户端推荐 | 本仓库 `main` 根目录的 `update.json` |
| 镜像 | `download.hita.haoyanhit.cn/beta/v<版本名>/HITA_v<版本名>.apk` |

旧客户端按固定的仓库名、分支名、清单路径和附件地址校验版本。保留这些入口、历史标签与已发布附件。不要把预发布放到正式仓库，部分旧正式客户端会选中它们。

## 发版步骤

1. 在源码仓库的 `beta` 分支固定构建提交，记录完整 SHA、版本名和构建号。用同一正式签名构建，核对两渠道的历史最高构建号。
2. 在本仓库的 `main` 上创建预发布标签，勾选 Pre-release，上传 `HITA_v<版本名>.apk` 和 `SHA256SUMS.txt`，在发布说明中附上主仓库构建提交链接。分发标签和自动生成的源码压缩包不能用于定位新版本的 Android 源码。
3. 核对 GitHub 附件、镜像和覆盖升级，按[发布流程](docs/release.md)生成候选清单。将主仓库实际构建提交填入 `release.sourceCommit`，用独立 PR 更新推荐。
4. 紧急停发时，保留文件并将 `enabled` 改为 `false`、`release` 改为 `null`。停发不依赖源码仓库或附件可用。

## 维护检查

使用 Python 3.10+ 和完整 Git 历史。以下命令在分发仓库根目录执行。源码核验只获取主仓库的 `beta` 引用并读取版本声明，不切换本地分支，也不执行 Android 构建脚本。

```bash
python -B -m tools.check_manifest
python -B -m tools.check_source --fetch
python -B -m unittest discover -v
```

[清单协议](docs/manifest.md) · [APK 验收](docs/apk.md) · [CI 与停发检查](docs/checks.md)
