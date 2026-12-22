# HITA Android 公测计划

这里提供 HITA Android 公测版（Beta）和候选版（RC）的安装包与更新说明。开发和问题跟踪集中在 [Android 主仓库](https://github.com/HIT-A/HITA_Android)。

[下载最新正式版](https://github.com/HIT-A/HITA_Android/releases/latest) · [查看公测发布记录](https://github.com/HIT-A/HITA_Android_Beta/releases) · [反馈问题](https://github.com/HIT-A/HITA_Android/issues)

## 参与公测

**HITA 3.3.5 尚未接入公测更新。** 在 GitHub 上关注本仓库不会改变应用内的更新设置。公测通道开放后，我们会在正式版更新说明中公布加入方式。

请在[公测发布页](https://github.com/HIT-A/HITA_Android_Beta/releases)查看可用版本。如果列表为空，请继续使用正式版。

| 版本 | 适用场景 |
| --- | --- |
| 正式版（Stable） | 日常使用，建议优先安装 |
| 公测版（Beta） | 提前体验新功能，帮助复现和验证问题 |
| 候选版（RC） | 正式发布前的最后一轮验证 |

## 安装前请留意

- 公测包可能影响课表、提醒和教务查询。安装前请备份重要的本地数据，考试或选课期间建议继续使用正式版。
- 请先阅读对应发布记录中的已知问题、升级条件和安装说明。用于覆盖升级的公测包会使用现有应用的数据，无法与同包名的正式版并排安装。
- 停止接收公测更新后，已安装的版本会继续保留。请等兼容且构建号更高的正式版发布后再覆盖升级。不要为了降级卸载应用，以免丢失本地课表和个人日程。
- 开发者诊断包使用独立包名，不在这里分发。

## 反馈问题

请先在 [主仓库 Issues](https://github.com/HIT-A/HITA_Android/issues) 搜索相似反馈。如果需要新建问题，可以复制下面的模板。

```text
应用版本与构建标识：
手机型号与 Android 版本：
校区、学生类型和登录方式（仅教务问题需要）：
复现步骤：
预期结果：
实际表现：
```

反馈内容对外公开。截图和日志请先脱敏，遮住姓名、学号、二维码、网址参数和个人课表等信息。请勿上传密码、验证码、Cookie 或令牌。

## 维护者资料

[公测更新清单](update.json) · [字段说明与停发规则](docs/manifest.md) · [JSON Schema](docs/update.schema.json)

在仓库根目录运行 `python -m tools.check_manifest` 可以离线检查清单。详细用法见[本地检查](docs/manifest.md#本地检查)。准备公测时按[预发布核验流程](docs/release.md)生成候选清单，其中包含 [APK 离线验收](docs/apk.md)。

[仓库检查与发版演练](docs/checks.md) · [发布前清单](docs/checks.md#发布前核对) · [紧急停发](docs/checks.md#紧急停发)
