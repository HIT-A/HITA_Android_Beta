import io
import json
import os
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import Request

from tests.samples import candidate, published_record
from tests.test_apk import REPORT, XML, badging
from tools.check_apk import SUMS
from tools.check_manifest import REPO, InvalidRelease, validate
from tools.check_release import _GitHubRedirect, verify_public


class Response(io.BytesIO):
    status = 200


class PublicReleaseTest(unittest.TestCase):
    """模拟 GitHub 读请求和 SDK 输出。使用真实的临时文件及摘要检查。"""

    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.sdk = Path(tmp.name)
        (self.sdk / "lib").mkdir()
        (self.sdk / "lib/apksigner.jar").touch()
        (self.sdk / ("aapt2.exe" if os.name == "nt" else "aapt2")).touch()
        self.record, self.files = published_record(candidate())
        self.release = validate(candidate())
        self.urls = []
        self.responses = {}
        self.api = "https://api.github.com/repos/HIT-A/HITA_Android_Beta/releases/tags/" + self.release.tag
        self.sums_url = f"{REPO}/releases/download/{self.release.tag}/{SUMS}"
        self.responses[self.sums_url] = self.files[SUMS]
        self.responses[self.release.download_url] = self.files[self.release.filename]

    def fetch(self, req, timeout):
        self.assertEqual(req.get_method(), "GET")
        self.assertIsNone(req.get_header("Authorization"))
        self.assertIsNone(req.get_header("Cookie"))
        self.assertGreater(timeout, 0)
        self.urls.append(req.full_url)
        if req.full_url == self.api:
            return Response(json.dumps(self.record).encode("utf-8"))
        data = self.responses[req.full_url]
        if isinstance(data, Exception):
            raise data
        return Response(data)

    def verify(self, report=REPORT):
        with patch("tools.check_release.build_opener") as opener, \
                patch("tools.check_apk.shutil.which", return_value="java"), \
                patch("tools.check_apk._run", side_effect=[report, badging(self.release), XML]) as sdk:
            opener.return_value.open.side_effect = self.fetch
            verify_public(self.release, self.sdk)
            self.assertEqual(sdk.call_count, 3)
            path = Path(sdk.call_args.args[1][-1])
            self.assertFalse(path.exists())

    def test_candidate_uses_only_expected_public_record_and_assets(self):
        self.verify()
        self.assertEqual(self.urls, [self.api, self.sums_url, self.release.download_url])

    def test_mismatched_snapshot_fails_before_any_binary_download(self):
        for field, value in [("published_at", "2026-12-23T00:00:00Z"), ("draft", True)]:
            self.urls.clear()
            self.record, _ = published_record(candidate())
            self.record[field] = value
            with self.assertRaises(InvalidRelease):
                self.verify()
            self.assertEqual(self.urls, [self.api])

    def test_truncated_oversized_and_wrongly_signed_apks(self):
        for data in [b"short", b"sample artifact!", b"sample artifacT"]:
            self.responses[self.release.download_url] = data
            with self.assertRaises(InvalidRelease):
                self.verify()
        self.responses[self.release.download_url] = self.files[self.release.filename]
        with self.assertRaisesRegex(InvalidRelease, "签名"):
            self.verify(report="")

    def test_private_url_never_appears_in_download_errors(self):
        query = "https://release-assets.githubusercontent.com/file?sig=private-value"
        for error in [TimeoutError(query), HTTPError(query, 404, "missing", {}, None)]:
            self.responses[self.sums_url] = error
            with self.assertRaises(InvalidRelease) as err:
                self.verify()
            self.assertNotIn("private-value", str(err.exception))
            self.assertNotIn(self.release.download_url, self.urls)

    def test_redirect_allows_only_https_github_asset_hosts(self):
        handler = _GitHubRedirect()
        req = Request(self.sums_url)
        host = "release-assets.githubusercontent.com"
        for target in [f"http://{host}/file", f"https://{host}.example.org/file",
                       f"https://{host}@example.org/file", "https://example.org/file"]:
            with self.assertRaises(InvalidRelease):
                handler.redirect_request(req, None, 302, "Found", {}, target)
        url = f"https://{host}/file?signature=temporary"
        redirected = handler.redirect_request(req, None, 302, "Found", {}, url)
        self.assertEqual(redirected.full_url, url)
