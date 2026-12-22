"""只读验收一份启用的公测清单及对应的公开 GitHub 预发布。"""

import argparse
import sys
from http.client import HTTPException
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

from .check_apk import SUMS
from .check_manifest import InvalidRelease, Release, load_manifest, read_json, require_newer, validate
from .prepare_candidate import RELEASES_API, SNAPSHOT_LIMIT, candidate_record, verify_assets


class _GitHubRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        url = urlsplit(newurl)
        if url.scheme != "https" or url.netloc not in {
            "release-assets.githubusercontent.com", "objects.githubusercontent.com",
        }:
            raise InvalidRelease("附件重定向目标不在 GitHub 下载域名范围内")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _download(url: str, destination: Path, limit: int) -> None:
    # 只使用固定仓库和已核对的文件名。请求不携带令牌，不打印临时下载链接。
    req = Request(url, headers={"User-Agent": "HITA-Beta-Release-Check"})
    try:
        with build_opener(_GitHubRedirect).open(req, timeout=30) as response:
            if response.status != 200:
                raise InvalidRelease(f"下载 {destination.name} 未返回完整响应")
            with destination.open("xb") as output:
                remaining = limit
                while block := response.read(min(remaining + 1, 1024 * 1024)):
                    remaining -= len(block)
                    if remaining < 0:
                        raise InvalidRelease(f"{destination.name} 超过预期大小")
                    output.write(block)
    except HTTPError as exc:
        raise InvalidRelease(f"下载 {destination.name} 失败，HTTP {exc.code}") from exc
    except InvalidRelease:
        raise
    except (HTTPException, OSError, ValueError) as exc:
        raise InvalidRelease(f"无法完整获取 {destination.name}，请检查网络与发布状态") from exc


def verify_public(release: Release, build_tools: Path) -> None:
    with TemporaryDirectory(prefix="hita-beta-") as directory:
        assets = Path(directory)
        record = assets / "release.json"
        _download(f"{RELEASES_API}/tags/{release.tag}", record, SNAPSHOT_LIMIT)
        document, sums = candidate_record(
            read_json(record, SNAPSHOT_LIMIT), release.version_code, release.source_commit,
        )
        if validate(document) != release:
            raise InvalidRelease("公开版本、发布时间、附件大小或摘要与候选清单不一致")
        _download(sums["browser_download_url"], assets / SUMS, sums["size"])
        _download(release.download_url, assets / release.filename, release.size_bytes)
        verify_assets(release, sums, assets, build_tools)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, help="待验收的候选清单")
    parser.add_argument("--after-code", type=int, required=True, help="此前两渠道历史最高构建号")
    parser.add_argument("--build-tools", type=Path, required=True, help="可信 Android SDK Build Tools 目录")
    args = parser.parse_args()
    try:
        release = require_newer(load_manifest(args.manifest), args.after_code)
        verify_public(release, args.build_tools)
    except (InvalidRelease, OSError) as exc:
        print(f"预发布验收失败：{exc}", file=sys.stderr)
        return 1
    print(f"{release.tag} 公开记录、附件和签名通过。请另行核实源码提交和覆盖安装效果。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
