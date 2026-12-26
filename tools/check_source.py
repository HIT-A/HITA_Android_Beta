"""核对推荐清单的构建提交与 Android 版本声明。只读取 Git 对象，不运行 Gradle。"""

import argparse
from pathlib import Path
import re
import subprocess
import sys

from .check_manifest import DEFAULT_MANIFEST, ROOT, InvalidRelease, Release, load_manifest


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
    parser.add_argument("--revision", default="HEAD", help="应包含构建提交的分支或版本")
    args = parser.parse_args()
    try:
        release = load_manifest(args.manifest)
        if release is None:
            print("已暂停推荐，跳过源码检查。")
            return 0
        check_source(release, args.revision)
    except InvalidRelease as exc:
        print(f"源码检查失败：{exc}", file=sys.stderr)
        return 1
    except (OSError, UnicodeError, subprocess.SubprocessError):
        print("无法读取构建提交或 app/build.gradle，请核实完整历史和路径。", file=sys.stderr)
        return 1
    print(f"已核对 {release.tag} 的源码提交 {release.source_commit} 和默认版本声明。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
