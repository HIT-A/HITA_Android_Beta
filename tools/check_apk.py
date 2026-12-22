"""离线核对公测清单、安装包、摘要和签名。不会安装、签名或上传文件。"""

import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

from .check_manifest import APP_ID, InvalidRelease, Release, load_manifest, read_limited, require_newer


# 来自已发布的 HITA v3.3.5。签名轮换须单独审核，绝不采信待测包提供的指纹。
SIGNER_SHA256 = "ddfb69251f16682a407d1c3119c476e7f8885e84a9e76ab1a856e9c93386def5"
SUMS = "SHA256SUMS.txt"


def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def check_files(release: Release, assets: Path) -> Path:
    if not assets.is_dir():
        raise InvalidRelease("找不到附件目录")
    names = {
        entry.name for entry in assets.iterdir()
        if entry.name.lower().endswith(".apk") or entry.name.lower() == SUMS.lower()
    }
    if names != {release.filename, SUMS}:
        raise InvalidRelease(f"目录须包含唯一的 {release.filename} 和 {SUMS}，请核对大小写")
    apk, sums = assets / release.filename, assets / SUMS
    if any(path.is_symlink() or not path.is_file() for path in (apk, sums)):
        raise InvalidRelease("附件必须是普通文件，不能是符号链接")
    expected = f"{release.sha256}  {release.filename}".encode("ascii")
    if read_limited(sums, 1024) not in (expected, expected + b"\n", expected + b"\r\n"):
        raise InvalidRelease(f"{SUMS} 须只含一行与清单匹配的摘要、两个空格及 APK 文件名")
    if apk.stat().st_size != release.size_bytes:
        raise InvalidRelease("APK 字节数与清单不一致")
    if file_sha256(apk) != release.sha256:
        raise InvalidRelease("APK 的 SHA-256 与清单不一致")
    return apk.resolve()


def _run(label: str, args: list[str]) -> str:
    try:
        result = subprocess.run(
            args, check=True, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, timeout=60, encoding="utf-8", errors="replace",
        )
    except subprocess.TimeoutExpired as exc:
        raise InvalidRelease(f"{label} 超时") from exc
    except (OSError, subprocess.CalledProcessError) as exc:
        raise InvalidRelease(f"{label} 执行失败，请检查工具路径、Java 环境和 APK") from exc
    return result.stdout


def check_signer(report: str) -> None:
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9A-Fa-f]{64})$", report, re.M)
    if "Number of signers: 1" not in report.splitlines() or len(digests) != 1:
        raise InvalidRelease("无法确认唯一的 APK 签名者")
    if digests[0].lower() != SIGNER_SHA256:
        raise InvalidRelease("APK 签名证书与 HITA 正式版不一致")
    if not re.search(r"^Verified using v(?:2|3|3\.1) scheme .+: true$", report, re.M):
        raise InvalidRelease("未验证到 APK v2 或 v3 签名")


def check_metadata(release: Release, badging: str, xml: str) -> None:
    packages = [line for line in badging.splitlines() if line.startswith("package:")]
    expected = (f"package: name='{APP_ID}' versionCode='{release.version_code}' "
                f"versionName='{release.version_name}'")
    if len(packages) != 1 or not (packages[0] + " ").startswith(expected + " "):
        raise InvalidRelease("APK 包名、构建号或版本名与清单不一致")
    if " split=" in packages[0] or "application-debuggable" in badging.splitlines():
        raise InvalidRelease("公测不接受分包或调试包")
    if not re.search(r"^\s*E: application\b", xml, re.M):
        raise InvalidRelease("无法核对 AndroidManifest.xml 的应用属性")
    # aapt2 badging 未必列出 testOnly 和 versionCodeMajor。未知值也要拒绝。
    for line in xml.splitlines():
        attr = re.match(
            r"\s*A: (?:[^= ]+:)?(debuggable|testOnly|versionCodeMajor|split|isSplitRequired)"
            r"(?:\([^)]*\))?=(.*)$", line,
        )
        if attr and (attr[1] == "split" or attr[2] not in {"0", "false", "0x0"}):
            raise InvalidRelease(f"公测不支持 AndroidManifest.xml 中的 {attr[1]} 属性值")


def check_apk(release: Release, assets: Path, build_tools: Path) -> None:
    apk = check_files(release, assets)
    sdk = build_tools.resolve()
    aapt = sdk / ("aapt2.exe" if os.name == "nt" else "aapt2")
    jar = sdk / "lib" / "apksigner.jar"
    java = shutil.which("java.exe" if os.name == "nt" else "java")
    if not java or not jar.is_file() or not aapt.is_file():
        raise InvalidRelease("需要 PATH 中的 Java 及含 aapt2 和 lib/apksigner.jar 的 Build Tools 目录")
    # 直接运行 jar，避免在 Windows 上把路径交给批处理解释器。
    report = _run("apksigner verify", [
        java, "-Xmx128m", "-jar", str(jar), "verify", "--verbose", "--print-certs", str(apk),
    ])
    check_signer(report)
    badging = _run("aapt2 badging", [str(aapt), "dump", "badging", str(apk)])
    xml = _run("aapt2 xmltree", [
        str(aapt), "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk),
    ])
    check_metadata(release, badging, xml)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, help="已启用的候选清单")
    parser.add_argument("--assets", type=Path, required=True, help="APK 与 SHA256SUMS.txt 所在目录")
    parser.add_argument("--build-tools", type=Path, required=True, help="Android SDK Build Tools 的版本目录")
    parser.add_argument("--after-code", type=int, required=True, help="两渠道历史最高构建号")
    args = parser.parse_args()
    try:
        release = require_newer(load_manifest(args.manifest), args.after_code)
        check_apk(release, args.assets, args.build_tools)
    except (InvalidRelease, OSError) as exc:
        print(f"附件校验失败：{exc}", file=sys.stderr)
        return 1
    print(f"本地附件通过，{release.tag}，构建号 {release.version_code}。未检查远端发布状态。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
