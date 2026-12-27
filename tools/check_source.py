"""从主仓库的 beta 历史核对公测源码和版本声明。不检出源码，不执行 Gradle。"""

import argparse
from pathlib import Path
import re
import subprocess
import sys

from .check_manifest import DEFAULT_MANIFEST, ROOT, InvalidRelease, Release, load_manifest


SOURCE_URL = "https://github.com/HIT-A/HITA_Android.git"
SOURCE_REF = "refs/remotes/hita-source/beta"


def fetch_source(root: Path = ROOT) -> str:
    # 固定仓库和引用。禁止从清单提供的地址下载或运行客户端代码。
    subprocess.run([
        "git", "fetch", "--quiet", "--no-tags", "--no-write-fetch-head",
        "--no-recurse-submodules", SOURCE_URL, f"refs/heads/beta:{SOURCE_REF}",
    ], cwd=root, check=True, timeout=150)
    return SOURCE_REF


def git(root: Path, *args: str) -> bytes:
    return subprocess.run(["git", *args], cwd=root, check=True, capture_output=True,
                          timeout=30).stdout


def check_source(release: Release, revision: str, root: Path = ROOT) -> None:
    sha = release.source_commit
    if git(root, "cat-file", "-t", sha).strip() != b"commit":
        raise InvalidRelease("sourceCommit 必须直接指向 Git 提交")
    head = git(root, "rev-parse", "--verify", "--end-of-options",
               revision + "^{commit}").decode("ascii").strip()
    try:
        git(root, "merge-base", "--is-ancestor", sha, head)
    except subprocess.CalledProcessError as exc:
        raise InvalidRelease("当前历史不包含 sourceCommit，请核实构建分支和克隆深度") from exc

    ref = f"{sha}:app/build.gradle"
    if int(git(root, "cat-file", "-s", ref)) > 1024 * 1024:
        raise InvalidRelease("构建脚本过大")
    gradle = git(root, "cat-file", "blob", ref).decode("utf-8")
    names = re.findall(r'''^def\s+appVersionNameValue\s*=\s*["']([^"'\r\n]+)["'][ \t]*$''',
                       gradle, re.MULTILINE)
    # 支持直接赋值及当前 VERSION_CODE 三元表达式的默认值。未知写法需更新检查器。
    codes = re.findall(
        r"^def\s+appVersionCodeValue\s*=\s*(?:[^\r\n]*envVersionCode[^\r\n]*"
        r"\s*\?\s*Integer\.parseInt\(envVersionCode\)\s*:\s*)?([0-9]+)[ \t]*$",
        gradle, re.MULTILINE,
    )
    if names != [release.version_name] or codes != [str(release.version_code)]:
        raise InvalidRelease("源码版本声明与清单不一致，请核对版本名、默认构建号和 VERSION_CODE")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", nargs="?", type=Path, default=DEFAULT_MANIFEST)
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--fetch", action="store_true", help="从主仓库读取 beta 分支")
    source.add_argument("--revision", default=SOURCE_REF, help="离线核对已获取的源码引用")
    args = parser.parse_args()
    try:
        release = load_manifest(args.manifest)
        if release is None:
            print("已暂停推荐，跳过源码检查。")
            return 0
        check_source(release, fetch_source() if args.fetch else args.revision)
    except InvalidRelease as exc:
        print(f"源码检查失败：{exc}", file=sys.stderr)
        return 1
    except (OSError, UnicodeError, subprocess.SubprocessError):
        print("无法读取 beta 构建提交或 app/build.gradle，请检查网络及完整历史并重试 --fetch。", file=sys.stderr)
        return 1
    print(f"已核对 {release.tag} 的源码提交 {release.source_commit} 和默认版本声明。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
