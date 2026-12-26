# HITA Android 公测开发规范

`HIT-A/HITA_Android_Beta` 的 `main` 同时维护 Android 公测源码和分发配置。根目录的 [update.json](update.json) 是客户端读取的推荐清单。源码合入和开放推荐分两次提交，便于确认哪份代码构建了用户收到的 APK。

## 环境与构建

使用 JDK 21、Android SDK Platform 35 和 36、Build Tools 36.0.0、Python 3.10+。通过仓库内的 Gradle Wrapper 构建。Windows 使用 `gradlew.bat`，Android SDK 路径写在本机 `local.properties`。

```bash
git clone https://github.com/HIT-A/HITA_Android_Beta.git
cd HITA_Android_Beta
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest :timetable-core:test
python -B -m unittest discover -v
```

诊断包使用 `cn.limpu.hita.diag`。签名文件、私有 SDK、账号凭据和本地配置不得入库。依赖配置和设备测试见 [Android 开发指南](README_DEV.md)。

## 目录与职责

| 路径 | 职责 |
| --- | --- |
| `app/` | Android 界面、业务逻辑、教务数据源和本地数据库 |
| `component/`、`style/`、`hitauser/` | 公共组件、样式和用户模块 |
| `timetable-core/` | 纯 Kotlin 的课表分享、比较逻辑，保持独立于 Android |
| `scripts/` | Android 工程检查与 CI 脚本 |
| `tools/`、`tests/` | 公测分发校验、候选清单生成及回归测试 |

## 提交与评审

1. 从最新 `main` 切出 `feat/*`、`fix/*` 或 `chore/*` 短期分支。每个 PR 聚焦一项改动，合并后清理临时分支。
2. 使用 Conventional Commits。PR 说明影响模块、复现步骤、验证结果和未覆盖场景。涉及数据库变更时附迁移与升级测试。
3. 教务改动注明校区、培养层次和接口类型。用合成数据复测，提交前移除真实课表、账号、请求头和设备日志。
4. 新增或替换图片、字体等二进制资源时同步审查 [资源摘要清单](tools/android_resources.json)。不要提交安装包、构建目录或签名材料。

## 合入检查

在完整克隆中执行。Android 检查以目标分支为基线，公测检查核对 Git 索引、分发清单及其历史。新增推荐还需要提供 Android Build Tools 路径。

```bash
git fetch origin
python -B scripts/check_repository.py --base-ref origin/main
python -B -m tools.check_manifest
python -B -m tools.check_source --revision HEAD
python -B -m tools.check_repository --base "$(git rev-parse origin/main)" --build-tools "$ANDROID_HOME/build-tools/36.0.0"
```

## 公测发布顺序

1. 合入源码并固定构建提交。使用唯一的 `3.x.y-beta.N` 或 `3.x.y-rc.N` 版本名，构建号高于已发布的正式版和公测版。
2. 从该提交构建、签名并验证 APK。新预发布标签指向构建提交，附件包含版本化 APK 和 `SHA256SUMS.txt`。镜像同步后比对 SHA-256。
3. 核对签名、版本、安装包摘要和升级路径。以构建提交的完整 SHA 填写 `sourceCommit`，单独提交 `update.json`。合并后复核远端推荐。
4. 暂停推荐时将 `enabled` 设为 `false`、`release` 设为 `null`。保留已发布标签和历史附件。

[发布流程](docs/release.md) · [清单协议](docs/manifest.md) · [APK 校验](docs/apk.md) · [CI 与停发检查](docs/checks.md)
