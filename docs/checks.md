# 仓库检查与发版演练

[Beta distribution checks](../.github/workflows/verify-beta.yml) 检查目标为 `main` 的 PR 和合并后推送到 `main` 的提交。它仅申请仓库内容读取权限，不需要签名私钥，不创建 Release、不上传文件、不修改推荐状态。维护者仍需审核 PR。检查本身不设置分支保护规则。

公测检查会先读取完整 Git 历史，确认启用清单中的 `sourceCommit` 可从候选提交追溯，且该提交的 `app/build.gradle` 版本名和默认构建号与清单一致。检查器只读取 Git 文件，无法证明 APK 一定由该提交构建，发布前仍须保留并核对构建记录。

[Android CI](../.github/workflows/android-ci.yml) 对源码、构建、资源等变更执行工程检查、JVM 测试、诊断包构建和模拟器测试。只改清单、指定的 Python 分发脚本及其测试等文件时跳过 Android 工作流，分发检查照常执行。

## 哪些变化需要下载

| 变更 | 检查方式 |
| --- | --- |
| 暂停或维持暂停 | 检查清单、Schema、测试和 Git 跟踪文件。跳过历史查询和附件下载。 |
| 仅改文档或脚本，推荐内容未变 | 额外比较基准清单，不重复下载。 |
| 首次推荐或更换版本 | 检查此前的构建号和标签。按标签读取公测仓库公开预发布记录，临时下载 APK 和 `SHA256SUMS.txt`，核对实际内容及签名。 |

版本检查沿主分支第一父提交追溯 `update.json`，包括停发前的推荐。新构建号必须高于历史推荐和已核实的正式版下限，已推荐过的标签不可复用。停发后恢复需另发更高构建号的新标签。检查新推荐时请使用完整历史，浅克隆无法证明最高构建号。

[仓库检查脚本](../tools/check_repository.py)中的 `STABLE_CODE` 当前取自正式版 3.3.5 的 `2026121601`。正式版更新时请根据真实构建记录同步提高此下限。公测仓库无法自行得知所有已发布但未进入推荐清单的构建，发版前仍要核对两渠道的历史最高值。

文件检查读取 Git 索引，拒绝安装包、签名材料、私钥标记、明文签名配置、符号链接和子模块。普通文件限 1 MiB 以内 UTF-8 文本。Android 图片、字体、Gradle Wrapper JAR 和客户端信任库仅限检查脚本指定的路径、格式及大小，并按 [资源清单](../tools/android_resources.json) 逐项比对 SHA-256。更新资源时复查来源和内容，计算文件 SHA-256，可使用 `sha256sum 文件路径` 或 PowerShell 的 `Get-FileHash -Algorithm SHA256`，同时提交资源和清单。检查无法撤回已推送的数据，请在本地先复核暂存区。发现真实私钥泄露时，停止分发并立即联系签名负责人，不要在公开报告粘贴密钥或日志原文。

## 本地演练

在仓库根目录使用 Git 和 Python 3.10+。以下测试用临时 Git 仓库、模拟的 GitHub 响应和 SDK 输出，不需要真实账号、网络、APK 或签名材料。

```sh
python -B -m unittest discover -v
python -B -m unittest tests.test_repository.RehearsalTest tests.test_public_release -v
```

第二条命令只跑演练。覆盖首次推荐、同版本免下载、紧急停发、拒绝旧构建或旧标签、切换新 RC、网络故障、附件损坏和强制加入 APK。模拟的正向结果不能代替真机升级测试。

用 PowerShell 7.5+ 可单独检查[清单结构](update.schema.json)。检查实际清单还需运行 Python 命令，它额外验证重复字段、日期和链接的一致性。

```powershell
Test-Json -LiteralPath ./update.json -SchemaFile ./docs/update.schema.json -ErrorAction Stop
python -B -m tools.check_manifest
python -B -m tools.check_source --revision HEAD
```

在提交前使用 `python -B -m tools.check_repository` 复核暂存文件及当前清单。本地默认与 `HEAD` 比较，已提交的改动请使用 `--base` 指定改动前的 40 位主分支提交 ID。新推荐还需提供 `--build-tools` 和真实的 `--after-code`。

## 发布前核对

- [ ] 核实此次发布的授权、目标仓库、源码提交、构建号和两渠道历史最高值。
- [ ] 按[预发布核验流程](release.md)核实公开预发布、两个原始附件、已知问题和更新说明。
- [ ] 在修改根目录清单之前，先用下面的命令独立校验候选。替换路径和数字。命令只访问公开的 GitHub 预发布及附件，临时文件在结束后清除。
- [ ] 确认正式版和上一公测版覆盖升级后数据完整，记录机型、系统版本和已验证的升级路径。若为首次公测，标明无上一公测包。
- [ ] 单独提交 `update.json` 的推荐 PR。检查变更范围和 CI 结果，人工决定是否合并。合并后核对主分支清单和检查结果。

```sh
python -B -m tools.check_release dist/candidate.json --after-code 2026121601 --build-tools "/path/to/Android/Sdk/build-tools/36.0.0"
```

遇到 GitHub 限流、找不到公开预发布、签名不符或下载不完整时，应保留原推荐并排查原因。公开记录中的时间、摘要和附件须与清单一致。维护者需核对构建记录中的源码提交 ID，并在提交推荐前运行 `python -B -m tools.check_source dist/candidate.json --revision HEAD`。

## 紧急停发

1. 只修改 `update.json`，按[暂停示例](manifest.md#两种状态)在同一个提交中将 `enabled` 设为 `false`，`release` 设为 `null`。不要删除清单。
2. 运行 `python -B -m tools.check_manifest --require-paused`。提交停发 PR，核对仅包含预期变化后由维护者合并。
3. 打开[主分支的实际清单](https://github.com/HIT-A/HITA_Android_Beta/blob/main/update.json)，确认两个字段都已更新。停发无需 GitHub 附件可用。
4. 停发只撤回应用内推荐。旧安装包和已公开的下载地址仍可能存在。需要修复时，使用更高构建号和新标签重新验收，不要引导用户卸载或降级。
