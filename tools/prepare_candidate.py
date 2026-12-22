"""离线核对 GitHub 预发布记录和附件，成功后仅在终端输出候选清单。"""

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path

from .check_apk import SUMS, check_apk
from .check_manifest import (
    APP_ID, REPO, InvalidRelease, Release, load_manifest, read_json, read_limited, require_newer, validate,
)


SNAPSHOT_LIMIT = 1024 * 1024
RELEASES_API = "https://api.github.com/repos/HIT-A/HITA_Android_Beta/releases"


def _asset(items: list, tag: str, name: str) -> dict:
    matches = [item for item in items if isinstance(item, dict) and item.get("name") == name]
    if len(matches) != 1:
        raise InvalidRelease("预发布需包含唯一的公测 APK 和 SHA256SUMS.txt")
    asset = matches[0]
    if asset.get("state") != "uploaded":
        raise InvalidRelease("附件尚未上传完成")
    if asset.get("browser_download_url") != f"{REPO}/releases/download/{tag}/{name}":
        raise InvalidRelease("附件下载路径与仓库、标签或文件名不符")
    if type(asset.get("size")) is not int or asset["size"] <= 0:
        raise InvalidRelease("附件大小无效")
    digest = asset.get("digest")
    if not isinstance(digest, str) or not re.fullmatch(r"sha256:[0-9a-f]{64}", digest):
        raise InvalidRelease("缺少 GitHub 提供的有效 SHA-256，请重新获取预发布记录")
    return asset


def candidate_record(snapshot: dict, version_code: int, source_commit: str) -> tuple[dict, dict]:
    release_id = snapshot.get("id")
    if (type(release_id) is not int or release_id <= 0
            or snapshot.get("url") != f"{RELEASES_API}/{release_id}"):
        raise InvalidRelease("请输入公测仓库中单个 Release 的完整 GitHub API 记录")
    if snapshot.get("draft") is not False or snapshot.get("prerelease") is not True:
        raise InvalidRelease("仅接受已公开的预发布记录")
    tag = snapshot.get("tag_name")
    if not isinstance(tag, str) or not tag.startswith("v"):
        raise InvalidRelease("预发布标签应为 v 加公测版本名")
    items = snapshot.get("assets")
    if not isinstance(items, list) or len(items) != 2:
        raise InvalidRelease("只接受两个发布附件，即 APK 和 SHA256SUMS.txt")
    apk = _asset(items, tag, f"HITA_{tag}.apk")
    sums = _asset(items, tag, SUMS)
    document = {
        "schemaVersion": 1,
        "channel": "beta",
        "applicationId": APP_ID,
        "enabled": True,
        "release": {
            "versionName": tag[1:],
            "versionCode": version_code,
            "downloadUrl": apk["browser_download_url"],
            "sizeBytes": apk["size"],
            "sha256": apk["digest"].removeprefix("sha256:"),
            "sourceCommit": source_commit,
            "publishedAt": snapshot.get("published_at"),
        },
    }
    if sums["size"] > 1024:
        raise InvalidRelease("GitHub 校验文件超过大小限制")
    return document, sums


def verify_assets(release: Release, sums: dict, assets: Path, build_tools: Path) -> None:
    check_apk(release, assets, build_tools)
    data = read_limited(assets / SUMS, 1024)
    if len(data) != sums["size"] or "sha256:" + hashlib.sha256(data).hexdigest() != sums["digest"]:
        raise InvalidRelease("本地 SHA256SUMS.txt 与 GitHub 附件不一致，请重新下载原文件")


def prepare(snapshot: dict, version_code: int, source_commit: str, after_code: int,
            assets: Path, build_tools: Path) -> dict:
    document, sums = candidate_record(snapshot, version_code, source_commit)
    release = require_newer(validate(document), after_code)
    verify_assets(release, sums, assets, build_tools)
    return document


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", type=Path, help="按标签获取的 GitHub Release JSON 文件")
    parser.add_argument("--assets", type=Path, required=True, help="从同一预发布下载的两个附件所在目录")
    parser.add_argument("--build-tools", type=Path, required=True, help="Android SDK Build Tools 版本目录")
    parser.add_argument("--version-code", type=int, required=True, help="构建记录中的 versionCode")
    parser.add_argument("--source-commit", required=True, help="构建所用的 Android 源码提交 ID")
    parser.add_argument("--after-code", type=int, required=True, help="本次候选之前两渠道历史最高构建号")
    parser.add_argument("--check", type=Path, help="只比对指定清单，不输出 JSON")
    args = parser.parse_args()
    try:
        document = prepare(
            read_json(args.snapshot, SNAPSHOT_LIMIT), args.version_code, args.source_commit,
            args.after_code, args.assets, args.build_tools,
        )
        if args.check is not None and load_manifest(args.check) != validate(document):
            raise InvalidRelease("指定清单与本次预发布或构建记录不一致")
    except (InvalidRelease, OSError) as exc:
        print(f"候选清单核验失败：{exc}", file=sys.stderr)
        return 1
    if args.check is None:
        print(json.dumps(document, indent=2))
    else:
        print("指定清单与本地预发布记录、构建信息和附件一致。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
