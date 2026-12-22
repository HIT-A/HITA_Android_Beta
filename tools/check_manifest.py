"""检查公测清单。只读本地文件，不下载、不发布。"""

import argparse
import json
import re
import sys
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
DEFAULT_MANIFEST = ROOT / "update.json"
REPO = "https://github.com/HIT-A/HITA_Android_Beta"
APP_ID = "cn.limpu.hita"
MAX_INT = 2_147_483_647
MANIFEST_LIMIT = 16 * 1024

# 不接受前缀 v、别名、前导零或非 ASCII 数字。
_PART = r"(?:0|[1-9][0-9]{0,8})"
_VERSION = rf"{_PART}\.{_PART}\.{_PART}-(?:beta|rc)\.[1-9][0-9]{{0,8}}"
_UTC = r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z"


class InvalidRelease(ValueError):
    """可直接展示给维护者的校验错误。"""


def _unique_keys(pairs: list[tuple[str, object]]) -> dict:
    result = {}
    for key, value in pairs:
        if key in result:
            raise InvalidRelease("JSON 中存在重复字段")
        result[key] = value
    return result


def _invalid_constant(_: str) -> None:
    raise InvalidRelease("JSON 不能包含非有限数值")


def read_limited(path: Path, limit: int) -> bytes:
    if not path.is_file():
        raise InvalidRelease(f"找不到普通文件 {path.name}")
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    if len(data) > limit:
        raise InvalidRelease(f"{path.name} 超过 {limit} 字节")
    return data


def read_json(path: Path, limit: int) -> dict:
    return parse_json(read_limited(path, limit), path.name)


def parse_json(data: bytes, label: str) -> dict:
    try:
        value = json.loads(
            data.decode("utf-8"),
            object_pairs_hook=_unique_keys,
            parse_constant=_invalid_constant,
        )
    except InvalidRelease:
        raise
    except (ValueError, RecursionError) as exc:
        raise InvalidRelease(f"{label} 需要无 BOM 的 UTF-8 JSON") from exc
    if not isinstance(value, dict):
        raise InvalidRelease(f"{label} 顶层必须是对象")
    return value


def _fields(value: dict, required: set[str], label: str) -> None:
    missing = required.difference(value)
    if missing:
        raise InvalidRelease(f"{label} 缺少字段 {', '.join(sorted(missing))}")
    if value.keys() != required:
        raise InvalidRelease(f"{label} 含有未定义的字段")


def _integer(value: object, field: str) -> int:
    # bool 是 int 的子类。此处必须拒绝 true、false 和小数。
    if type(value) is not int or not 1 <= value <= MAX_INT:
        raise InvalidRelease(f"{field} 必须是 1 至 {MAX_INT} 的整数")
    return value


def _match(value: object, pattern: str, field: str) -> str:
    if not isinstance(value, str) or not re.fullmatch(pattern, value):
        raise InvalidRelease(f"{field} 格式错误")
    return value


@dataclass(frozen=True)
class Release:
    version_name: str
    version_code: int
    size_bytes: int
    sha256: str
    source_commit: str
    published_at: str

    @property
    def tag(self) -> str:
        return "v" + self.version_name

    @property
    def filename(self) -> str:
        return f"HITA_{self.tag}.apk"

    @property
    def download_url(self) -> str:
        return f"{REPO}/releases/download/{self.tag}/{self.filename}"


def validate(document: dict) -> Release | None:
    _fields(document, {"schemaVersion", "channel", "applicationId", "enabled", "release"}, "清单")
    if _integer(document["schemaVersion"], "schemaVersion") != 1:
        raise InvalidRelease("不支持此 schemaVersion")
    if document["channel"] != "beta" or document["applicationId"] != APP_ID:
        raise InvalidRelease("仅接受 HITA Android 公测渠道")
    if type(document["enabled"]) is not bool:
        raise InvalidRelease("enabled 必须是布尔值")
    data = document["release"]
    if not document["enabled"]:
        if data is not None:
            raise InvalidRelease("暂停时必须清空 release，值应为 null")
        return None

    if not isinstance(data, dict):
        raise InvalidRelease("启用时 release 必须是完整对象")
    required = {
        "versionName", "versionCode", "sizeBytes", "sha256",
        "sourceCommit", "publishedAt", "downloadUrl",
    }
    _fields(data, required, "release")
    release = Release(
        version_name=_match(data["versionName"], _VERSION, "versionName"),
        version_code=_integer(data["versionCode"], "versionCode"),
        size_bytes=_integer(data["sizeBytes"], "sizeBytes"),
        sha256=_match(data["sha256"], "[0-9a-f]{64}", "sha256"),
        source_commit=_match(data["sourceCommit"], "[0-9a-f]{40}", "sourceCommit"),
        published_at=_match(data["publishedAt"], _UTC, "publishedAt"),
    )
    if data["downloadUrl"] != release.download_url:
        raise InvalidRelease("downloadUrl 必须精确对应本仓库、版本标签和 APK 文件名")
    try:
        datetime.strptime(release.published_at, "%Y-%m-%dT%H:%M:%SZ")
    except ValueError as exc:
        raise InvalidRelease("publishedAt 不是有效的 UTC 日期") from exc
    return release


def load_manifest(path: Path = DEFAULT_MANIFEST) -> Release | None:
    return validate(read_json(path, MANIFEST_LIMIT))


def require_newer(release: Release | None, after_code: int) -> Release:
    _integer(after_code, "历史最高构建号")
    if release is None:
        raise InvalidRelease("公测已暂停，没有可核验的候选版本")
    if release.version_code <= after_code:
        raise InvalidRelease("versionCode 必须高于正式和公测渠道已发布的最高构建号")
    return release


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, nargs="?", default=DEFAULT_MANIFEST)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--require-paused", action="store_true", help="要求处于暂停状态")
    mode.add_argument("--after-code", type=int, help="要求候选构建号大于指定的历史最高值")
    args = parser.parse_args()
    try:
        release = load_manifest(args.manifest)
        if args.require_paused and release is not None:
            raise InvalidRelease("预期暂停，实际仍有推荐版本")
        if args.after_code is not None:
            require_newer(release, args.after_code)
    except (InvalidRelease, OSError) as exc:
        print(f"清单校验失败：{exc}", file=sys.stderr)
        return 1
    if release is None:
        print("清单通过，当前已暂停公测推荐。")
    else:
        print(f"清单通过，候选版本 {release.tag}，构建号 {release.version_code}。尚未检查 APK。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
