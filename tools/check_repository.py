"""检查公测仓库的跟踪文件和版本历史。只在推荐新版本时在线验收附件。"""

import argparse
import hashlib
import re
import subprocess
import sys
from pathlib import Path

from .check_manifest import (
    MANIFEST_LIMIT, ROOT, InvalidRelease, Release, parse_json, require_newer, validate,
)
from .check_release import verify_public


# 目前已核实的正式版 v3.3.5。后续正式发版时同步抬高下限。
STABLE_CODE = 2026121601
BLOCKED = re.compile(
    r"(^|/)(?:dist/|\.env(?:\.|$)|(?:local|keystore|signing)\.properties$|sha256sums\.txt$)"
    r"|\.(?:apk|apks|aab|idsig|jks|keystore|p12|pfx|pkcs12|pem|pk8|key)(?:\.|$)",
    re.I,
)
PRIVATE = re.compile(
    rb"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----"
    rb"|^\s*(?:storePassword|keyPassword|signingPassword)\s*[:=]\s*\S",
    re.I | re.M,
)


def git(*args: str) -> bytes:
    return subprocess.run(
        ["git", *args], cwd=ROOT, check=True, capture_output=True, timeout=30,
    ).stdout


def blob(ref: str, limit: int) -> bytes:
    if int(git("cat-file", "-s", ref)) > limit:
        raise InvalidRelease("文件超过允许大小")
    return git("cat-file", "blob", ref)


RESOURCES = "tools/android_resources.json"
TEXT_LIMIT = 1024 * 1024
RESOURCE_LIMIT = 8 * TEXT_LIMIT
# 只允许登记工程中使用的图片、字体以及确切位置的包装器和信任库。
RESOURCE_PATH = re.compile(
    r"app/src/main/(?:ic_launcher-playstore\.png|"
    r"assets/blog/(?:[\w-]+\.ttf|katex/fonts/[\w-]+\.woff2)|"
    r"res/(?:font/[\w-]+\.ttf|(?:drawable|mipmap)(?:-[\w-]+)?/[\w-]+\.(?:png|webp|jpg)))"
    r"|gradle/wrapper/gradle-wrapper\.jar|component/src/main/res/raw/hita\.bks",
    re.ASCII,
)
HEADERS = {
    ".png": b"\x89PNG\r\n\x1a\n", ".jpg": b"\xff\xd8\xff", ".webp": b"RIFF",
    ".woff2": b"wOF2", ".ttf": b"\x00\x01\x00\x00", ".jar": b"PK\x03\x04", ".bks": b"\x00\x00\x00\x02",
}


def resource_pins(data: bytes) -> dict[str, str]:
    pins = parse_json(data, RESOURCES)
    for name, digest in pins.items():
        if not RESOURCE_PATH.fullmatch(name) or not isinstance(digest, str) or not re.fullmatch("[0-9a-f]{64}", digest):
            raise InvalidRelease("Android 资源清单包含未允许的路径或无效 SHA-256")
    return pins


def check_file(path: str, mode: bytes, oid: str, *, expected: str | None = None, reader=None) -> None:
    if mode not in {b"100644", b"100755"} or BLOCKED.search(path):
        raise InvalidRelease("禁止提交安装包、签名材料、本地配置、符号链接或子模块")
    data = (reader or blob)(oid, RESOURCE_LIMIT if expected else TEXT_LIMIT)
    if PRIVATE.search(data):
        raise InvalidRelease("发现疑似签名材料")
    if expected is not None:
        if mode != b"100644" or not RESOURCE_PATH.fullmatch(path):
            raise InvalidRelease("仅允许登记的普通 Android 资源文件")
        suffix = Path(path).suffix
        if not data.startswith(HEADERS[suffix]) or (suffix == ".webp" and data[8:12] != b"WEBP"):
            raise InvalidRelease("Android 资源类型不符")
        if hashlib.sha256(data).hexdigest() != expected:
            raise InvalidRelease("Android 资源 SHA-256 不符")
        return
    if RESOURCE_PATH.fullmatch(path) or b"\0" in data or data.startswith(b"PK\x03\x04"):
        raise InvalidRelease("发现未登记的 Android 资源或二进制文件")
    try:
        data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise InvalidRelease("仅接受 UTF-8 文本") from exc


def check_index() -> int:
    entries = {}
    for entry in git("ls-files", "--stage", "-z").split(b"\0"):
        if not entry:
            continue
        meta, path = entry.split(b"\t", 1)
        mode, oid, stage = meta.split()
        if stage != b"0":
            raise InvalidRelease("Git 索引有未解决的冲突")
        entries[path.decode("utf-8", errors="surrogateescape")] = mode, oid.decode("ascii")
    if "update.json" not in entries:
        raise InvalidRelease("Git 索引缺少 update.json")

    # 同一个进程逐项读取暂存的 blob，先看长度再读取内容，避免按工作区内容放行。
    with subprocess.Popen(["git", "cat-file", "--batch"], cwd=ROOT,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
        def read(oid: str, limit: int) -> bytes:
            proc.stdin.write(oid.encode("ascii") + b"\n")
            proc.stdin.flush()
            header = proc.stdout.readline().split()
            if len(header) != 3 or header[:2] != [oid.encode("ascii"), b"blob"] or not header[2].isdigit():
                raise InvalidRelease("Git 索引对象不可读取")
            size = int(header[2])
            if size > limit:
                raise InvalidRelease("文件超过允许大小")
            data = proc.stdout.read(size)
            if len(data) != size or proc.stdout.read(1) != b"\n":
                raise InvalidRelease("Git 索引对象不完整")
            return data

        pins = resource_pins(read(entries[RESOURCES][1], TEXT_LIMIT)) if RESOURCES in entries else {}
        if pins.keys() - entries.keys():
            raise InvalidRelease("Android 资源清单中存在未跟踪的文件")
        for path, (mode, oid) in entries.items():
            try:
                check_file(path, mode, oid, expected=pins.get(path), reader=read)
            except InvalidRelease as exc:
                raise InvalidRelease(f"{path!r} 未通过检查，{exc}") from exc
        proc.stdin.close()
        if proc.wait(timeout=30):
            raise InvalidRelease("Git 索引读取失败")
    return len(entries)


def previous_releases(base: str) -> list[Release | None]:
    if not re.fullmatch("[0-9a-f]{40}", base):
        raise InvalidRelease("需要完整的基准提交 ID")
    if git("rev-parse", "--is-shallow-repository").strip() != b"false":
        raise InvalidRelease("校验新版本需要完整的主分支历史")
    commits = git(
        "log", "--first-parent", "--no-renames", "--diff-filter=AM",
        "--format=%H", base, "--", "update.json",
    ).decode("ascii").splitlines()
    if not commits:
        raise InvalidRelease("未找到基准清单，无法确定此前的公测构建号")
    # 从最近的主分支版本向前查，停发不会抹掉此前推荐过的最高构建号。
    return [
        validate(parse_json(blob(f"{commit}:update.json", MANIFEST_LIMIT), "历史清单"))
        for commit in commits
    ]


def is_new_release(current: Release, history: list[Release | None], after_code: int) -> bool:
    if current == history[0]:
        return False
    old = [item for item in history if item is not None]
    require_newer(current, max([STABLE_CODE, after_code] + [item.version_code for item in old]))
    if any(item.tag == current.tag for item in old):
        raise InvalidRelease("不能复用已推荐过的公测标签，请发布新版本")
    return True


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", help="变更前的主分支提交 ID，本地默认使用 HEAD")
    parser.add_argument("--after-code", type=int, default=STABLE_CODE, help="额外的历史最高构建号")
    parser.add_argument("--build-tools", type=Path, help="新推荐需提供 Android SDK Build Tools 路径")
    args = parser.parse_args()
    try:
        count = check_index()
        print(f"已核对 {count} 个 Git 跟踪文件。")
        current = validate(parse_json(blob(":update.json", MANIFEST_LIMIT), "暂存的 update.json"))
        if current is None:
            print("推荐已暂停，无需访问预发布或下载附件。")
            return 0
        base = args.base if args.base is not None else git("rev-parse", "HEAD").decode().strip()
        if not is_new_release(current, previous_releases(base), args.after_code):
            print("推荐版本未变，无需重复下载。")
            return 0
        if args.build_tools is None:
            raise InvalidRelease("新推荐必须指定 --build-tools 以核验 APK")
        verify_public(current, args.build_tools)
        print(f"{current.tag} 的公开预发布和 APK 验收通过。")
    except (InvalidRelease, OSError, subprocess.SubprocessError) as exc:
        print(f"仓库检查失败：{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
