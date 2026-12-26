# 公测更新清单 v1

[主分支根目录的 update.json](../update.json) 记录本仓库当前推荐的**一个**公测安装包。它只供已主动加入公测、且支持此协议的客户端读取。HITA 3.3.5 尚未接入。修改清单不会上传 APK、创建 GitHub Release 或让旧版客户端加入公测。

## 两种状态

新建仓库和暂停推荐时，清单均使用以下完整内容。

```json
{
  "schemaVersion": 1,
  "channel": "beta",
  "applicationId": "cn.limpu.hita",
  "enabled": false,
  "release": null
}
```

- **暂停**时，`enabled` 为 `false`，`release` 必须为 `null`。不要留下旧链接、空字符串或示例包。
- **推荐**时，`enabled` 为 `true`，`release` 必须是下表定义的完整对象。仅在对应的 GitHub 预发布及附件已经验证后，才用同一个提交切换这两个字段。

顶层其余三个字段固定不变。文件使用 UTF-8 无 BOM，最多 16 KiB。字段区分大小写，禁止重复键、额外字段、空值占位和数字字符串。结构定义见 [JSON Schema](update.schema.json)。

## 本地检查

在仓库根目录使用 Python 3.10 或更高版本运行[清单检查工具](../tools/check_manifest.py)。只需标准库，不访问网络，不修改文件。Windows 终端中文显示异常时，可在 `python` 后加 `-X utf8`。

```sh
python -m tools.check_manifest
python -m unittest discover -v
```

按这次操作的目的，选择一条额外检查。

| 操作 | 命令 |
| --- | --- |
| 暂停或首次初始化 | `python -m tools.check_manifest --require-paused` |
| 检查尚未提交的候选清单 | `python -m tools.check_manifest dist/candidate.json --after-code 2026121601` |

示例数字是 3.3.5 的构建号。实际使用时，请换成发布记录中正式和公测两边的历史最高值。`--after-code` 要求清单启用且构建号严格递增。两条命令都以退出码 0 表示通过。

JSON Schema 可供编辑器检查结构。脚本另外核对重复键、真实日期、文件大小限制以及下载路径中的两个版本号。清单检查通过仅表示元数据符合约定，实际安装包和签名请按 [APK 离线验收](apk.md)另行核对。

## 推荐版本的字段

| 字段 | 内容及来源 |
| --- | --- |
| `versionName` | APK 中的版本名，格式为 `X.Y.Z-beta.N` 或 `X.Y.Z-rc.N`。各段使用十进制整数，最多九位，不补前导零。N 从 1 开始。 |
| `versionCode` | Android APK 实际构建号，取 1 至 2147483647 的整数。每次发布须高于所有已发正式和公测包，包括已停发的包。 |
| `downloadUrl` | 本仓库对应预发布下该 APK 的 HTTPS 下载地址。用下方固定模板逐字比对。 |
| `sizeBytes` | APK 的实际字节数，取 1 至 2147483647 的整数。 |
| `sha256` | 最终签名 APK 的 SHA-256，64 位小写十六进制，必须与 `SHA256SUMS.txt` 中这个文件的摘要一致。 |
| `sourceCommit` | 构建 APK 时使用的 **Android 源码**完整 Git 提交 ID，40 位小写十六进制。构建提交须在本仓库的 Git 历史中可达，填写打包时的提交号，单独发布清单后仍沿用该值。 |
| `publishedAt` | GitHub Release 的 `published_at`，精确到秒的 UTC 时间，格式为 `YYYY-MM-DDTHH:mm:ssZ`。 |

`{versionName}` 取同一条记录中的版本名，不含前缀 `v`。标签、文件名和下载地址必须完全对应。

```text
v{versionName}
HITA_v{versionName}.apk
https://github.com/HIT-A/HITA_Android_Beta/releases/download/v{versionName}/HITA_v{versionName}.apk
```

更新说明展示对应预发布的正文。不要按列表顺序选择第一个 APK，也不要用正式仓库、短链接、带参数的地址或其他附件代替。

## 读取与退出

1. 只有用户主动加入公测时才读取这份清单。正式版更新检查独立进行，诊断版不走本通道。
2. 对下载的清单先检查结构、版本名、下载地址和发布时间。未知协议、请求失败、校验失败或已暂停时，跳过本次公测推荐，不改用历史公测或缓存里的旧下载地址。
3. 只考虑构建号高于本机的兼容更新。下载前及交给安装器前，复核订阅与推荐状态。已退出、已暂停、目标变动或无法确认时，终止本次公测安装流程。
4. 包名、版本名、构建号、字节数和 SHA-256 均须与文件一致。还要核对 Android 签名与当前安装包兼容。摘要只能校验文件一致性，不能替代签名检查。
5. 退出公测后保留现有安装和数据，等待构建号更高、支持现有数据库的正式版。停发不能卸载用户已安装的包，也无法撤销已分享的下载地址。

客户端按 `main` 根目录的 `update.json` 读取推荐。仅合入 Android 源码不会更新推荐。提交前运行 `python -B -m tools.check_source --revision HEAD` 核对构建源码。
