# 公测 APK 离线验收

仅维护者需要运行这一步。工具只读取本地文件，不联网、不安装、不签名、不发布。没有可用的公测安装包时，保持 [update.json](../update.json) 暂停即可。

如果手上只有预发布记录和附件，可直接[从预发布生成候选清单](release.md)。该流程已包含本页的全部 APK 检查。

## 准备文件

1. 使用 Python 3.10+、可在终端运行的 Java 和 Android SDK Build Tools。已在 JDK 17、Build Tools 36.0.0 上核对过输出。请使用自己安装的工具目录，不要运行附件里的工具。
2. 按[清单字段说明](manifest.md#推荐版本的字段)准备 `dist/candidate.json`。请用构建记录核实 Android 源码提交和版本信息。`publishedAt` 取 GitHub 预发布记录中的 UTC 发布时间。
3. 在独立的 `dist/assets/` 下放入从同一次预发布下载的 APK 和 `SHA256SUMS.txt`。检查时不要修改这些文件。不要把下载目录、安装包或签名密钥提交进 Git。

安装包文件名为 `HITA_v{versionName}.apk`。校验文件使用 ASCII 编码，仅包含一行小写 SHA-256、两个半角空格和文件名。不加路径、引号或星号。可有一个 LF 或 CRLF 结尾。

```text
{64 位小写十六进制摘要}  HITA_v{versionName}.apk
```

## 运行检查

从仓库根目录执行。将工具路径换成 SDK 的具体版本目录。`2026121601` 仅为 3.3.5 的示例值，必须换成**本次候选之前**正式版和公测版已发构建号的最高值，含已停发的版本。

```sh
python -m tools.check_apk dist/candidate.json --assets dist/assets --build-tools "/path/to/Android/Sdk/build-tools/36.0.0" --after-code 2026121601
```

Windows PowerShell 示例（默认 SDK 路径）

```powershell
python -m tools.check_apk dist/candidate.json --assets dist/assets --build-tools "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0" --after-code 2026121601
```

[工具](../tools/check_apk.py)按以下顺序检查，任意一步失败都返回非零退出码。

- 先检查候选清单、渠道、版本格式与构建号。这里要求一份有效的推荐候选，暂停清单会被拒绝。
- 核对附件名称、文件字节数、清单与校验文件中的摘要，重新计算 APK 的 SHA-256。
- 使用 [apksigner](https://developer.android.com/tools/apksigner) 验证 APK 签名，要求唯一签名者、有效的 v2 或 v3 签名，以及与正式版相同的签名证书。
- 使用 [AAPT2](https://developer.android.com/tools/aapt2) 读取包名、构建号、版本名和应用属性。拒绝诊断包、调试包、仅供测试的包、拆分 APK 和超出清单整数范围的长构建号。

## 签名基准

工具固定使用 [HITA v3.3.5 正式版](https://github.com/HIT-A/HITA_Android/releases/tag/v3.3.5) 的公开签名证书 SHA-256。可用以下命令独立复核已核实来源的历史正式包。

```sh
apksigner verify --verbose --print-certs HITA_v3.3.5.apk
```

```text
Signer #1 certificate SHA-256 digest: ddfb69251f16682a407d1c3119c476e7f8885e84a9e76ab1a856e9c93386def5
```

这个指纹识别签名证书。每个 APK 文件都有自己的摘要，请勿把证书指纹填入 `sha256`。如需轮换签名证书，先单独复核升级兼容性和信任来源，不能按候选包显示的指纹直接更换基准。

工具执行成功只表示本地附件通过了上述核对。维护者还需核实 GitHub 发布状态、源码提交、更新说明和实际覆盖安装效果。检查失败时保留原推荐或按[停发规则](manifest.md#两种状态)暂停，切勿通过改名或降低构建号门槛放行。
