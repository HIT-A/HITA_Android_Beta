# 从预发布到候选清单

在 `HIT-A/HITA_Android_Beta` 的 `main` 上维护公测源码和分发清单。工具只读本地文件，**不会**创建发布、修改 `update.json` 或向用户推送。

## 1. 整理构建记录

记录本次 APK 的 `versionName`、`versionCode`、Android 源码的完整提交 ID，以及本次候选之前正式与公测两边已发布过的最高构建号。先将版本改动合入 `main` 并推送。通过 `git rev-parse HEAD` 记录干净构建所用的完整提交号。确认 `app/build.gradle` 中版本名和默认构建号与本次实际构建一致，避免环境变量 `VERSION_CODE` 导致差异。后续单独更新清单时保留该提交号。较新的正式版也要能覆盖公测版，安排后续构建号时请一并考虑。

单独核实发布授权，按[公测协议](manifest.md#推荐版本的字段)准备下列内容。

| 项目 | 约定 |
| --- | --- |
| 目标仓库 | `HIT-A/HITA_Android_Beta` |
| 标签 | `v{versionName}`，版本名须有 `-beta.N` 或 `-rc.N` 后缀 |
| 新标签目标 | 指向已推送的构建提交，保留原有标签，不重打旧标签 |
| 发布类型 | GitHub 预发布，勾选 `Set as a pre-release` |
| 上传附件 | 只上传 `HITA_v{versionName}.apk` 和 [SHA256SUMS.txt](apk.md#准备文件) |

先在草稿中校对。公开预发布后，任何可访问仓库的人都能下载，暂停应用内推荐也不能收回文件。操作说明见 [GitHub 发布管理](https://docs.github.com/en/repositories/releasing-projects-on-github/managing-releases-in-a-repository)。

发布说明可用下面的提纲。发布前请将每行内容替换为真实记录，删除空项。

```text
适用人群和支持的升级起点
本次更新内容及希望重点验证的操作
已知问题、受影响校区和临时解决办法
备份要求、覆盖安装和退出公测的方法
版本名、构建号、Android 源码提交及 APK 的 SHA-256
反馈入口及脱敏提醒
```

## 2. 下载并核对公开记录

使用 [GitHub 按标签查询发布记录的接口](https://docs.github.com/en/rest/releases/releases#get-a-release-by-tag-name)。将下方地址的 `{tag}` 替换为完整标签，保留开头的 `v`。用浏览器另存返回的单个 JSON 对象为 `dist/release.json`。文件应为 UTF-8 无 BOM，最多 1 MiB。不要保存登录页、发布列表或浏览器渲染的 HTML。

```text
https://api.github.com/repos/HIT-A/HITA_Android_Beta/releases/tags/{tag}
```

从同一个预发布页面重新下载两个原始附件，放到 `dist/assets/`。不要重存校验文件，转换换行符也会改变文件摘要。使用本地可信的 [Java 和 Android SDK Build Tools](apk.md#准备文件)。

## 3. 生成并复核候选内容

在公测仓库根目录执行下面的命令。请将花括号连同内容一起替换为真实值，勿直接使用示例占位符。

```sh
python -m tools.prepare_candidate dist/release.json --assets dist/assets --build-tools "{Build Tools 版本目录}" --after-code {此前最高构建号} --version-code {本次构建号} --source-commit {Android源码完整提交ID}
```

[工具](../tools/prepare_candidate.py)核对仓库、预发布标记、发布时间、标签、两个附件的上传状态、下载地址、大小和 [GitHub 附件摘要](https://docs.github.com/en/rest/releases/assets#get-a-release-asset)。随后执行 [APK 离线验收](apk.md)，包含实际文件摘要与正式签名校验。缺少摘要、记录不一致或校验失败时返回非零退出码，不输出候选 JSON。

- 通过时终端会显示一份 `enabled` 为 `true` 的候选清单。只把它另存为 `dist/candidate.json`。请勿将终端输出重定向到仓库根目录的 `update.json`。
- 给同一命令追加 `--check dist/candidate.json`，可复核另存的清单。校验成功时只输出结果，不再打印 JSON。
- 离线快照不能证明发布仍然可访问。`sourceCommit` 由维护者提供。用 `python -B -m tools.check_source dist/candidate.json --revision HEAD` 核对源码可达性和版本声明。请另行核对可信构建记录、下载可用性、更新说明和实际升级效果。

## 4. 单独审核是否推荐

历史版本 `3.3.6-beta.6` 的标签指向整合前的分发记录。需要复现该版时，按清单中的 [构建提交](https://github.com/HIT-A/HITA_Android_Beta/commit/27c4827be8ab503b06c62fa5e39a68a711cae725) 检出源码。

提交之前逐项完成[发布前核对](checks.md#发布前核对)。如需撤回推荐，直接执行[紧急停发](checks.md#紧急停发)，无需重新下载出问题的安装包。

1. 在测试设备上从受支持的正式版和上一个公测版覆盖安装，核实课表、日程和账号归属。首次公测没有上一公测版本时，记录这一点。
2. 只有确定要开放推荐时，才在公测仓库的单独 PR 中更新 `update.json`。合并前重新下载快照和附件，使用同一组构建信息追加 `--check update.json` 核对拟合并内容。严禁提交 APK、密钥、本地构建记录或整个 `dist/`。
3. 合并后读取公测仓库主分支上的实际清单并复核。若不再推荐，按[停发规则](manifest.md#两种状态)将 `enabled` 设为 `false` 并将 `release` 设为 `null`，使用 `python -m tools.check_manifest --require-paused` 检查。
4. 需要替换错误安装包时，另发构建号更高、使用新标签的修复版。不要用同名文件静默替换已经分发的 APK。
