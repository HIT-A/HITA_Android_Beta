import hashlib
import io
import json
import sys
import unittest
from contextlib import redirect_stderr, redirect_stdout
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from tests.samples import candidate, paused
from tools.check_apk import SUMS, check_files
from tools.check_manifest import REPO, validate
from tools.prepare_candidate import SNAPSHOT_LIMIT, main


class CandidateTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(prefix="公测候选 ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.record = self.root / "release.json"
        self.output = self.root / "candidate.json"
        self.prepare_record("3.3.7-rc.1")

    def prepare_record(self, version):
        self.expected = candidate(version)
        release = validate(self.expected)
        self.snapshot = {
            "id": 21, "url": "https://api.github.com/repos/HIT-A/HITA_Android_Beta/releases/21",
            "tag_name": release.tag, "draft": False, "prerelease": True,
            "published_at": release.published_at, "body": "发布说明", "assets": [],
        }
        for name, data in [
            (SUMS, f"{release.sha256}  {release.filename}\n".encode("ascii")),
            (release.filename, b"sample artifact"),
        ]:
            (self.root / name).write_bytes(data)
            self.snapshot["assets"].append({
                "name": name, "state": "uploaded", "size": len(data),
                "digest": "sha256:" + hashlib.sha256(data).hexdigest(),
                "browser_download_url": f"{REPO}/releases/download/{release.tag}/{name}",
            })

    def invoke(self, snapshot, *extra, success=False):
        data = snapshot if isinstance(snapshot, bytes) else json.dumps(snapshot).encode("utf-8")
        self.record.write_bytes(data)
        args = ["prepare_candidate", str(self.record), "--assets", str(self.root),
                "--build-tools", str(self.root), "--version-code", "2026122201",
                "--after-code", "2026121601", "--source-commit", "abc12345" * 5, *extra]
        out, err = io.StringIO(), io.StringIO()
        # 保留真实文件、大小和摘要检查，SDK 命令由 test_apk 单独覆盖。
        with patch.object(sys, "argv", args), redirect_stdout(out), redirect_stderr(err), patch(
            "tools.prepare_candidate.check_apk", side_effect=lambda rel, assets, sdk: check_files(rel, assets),
        ) as sdk_check:
            code = main()
        self.assertEqual(code, 0 if success else 1, err.getvalue())
        if success:
            sdk_check.assert_called_once_with(validate(self.expected), self.root, self.root)
            self.assertEqual(err.getvalue(), "")
        else:
            self.assertEqual(out.getvalue(), "")
            self.assertIn("核验失败", err.getvalue())
        self.assertEqual(data, self.record.read_bytes())
        return out.getvalue()

    def test_produces_exact_candidate_for_both_orders_and_both_channels(self):
        for order in range(2):
            self.snapshot["assets"].reverse()
            self.assertEqual(json.loads(self.invoke(self.snapshot, success=True)), self.expected)
        (self.root / validate(self.expected).filename).unlink()
        self.prepare_record("3.3.7-beta.1")
        self.assertEqual(json.loads(self.invoke(self.snapshot, success=True)), self.expected)
        self.assertFalse(self.output.exists())

    def test_check_is_read_only_and_detects_drift(self):
        for document in [paused(), candidate(), self.expected]:
            before = json.dumps(document).encode("utf-8")
            self.output.write_bytes(before)
            output = self.invoke(self.snapshot, "--check", str(self.output), success=document == self.expected)
            self.assertNotIn("downloadUrl", output)
            self.assertEqual(before, self.output.read_bytes())
        self.invoke(self.snapshot, "--source-commit", "0" * 40, "--check", str(self.output))

    def test_rejects_draft_stable_wrong_repository_or_timestamp(self):
        for field, value in [
            ("id", True), ("url", self.snapshot["url"].replace("_Beta", "")), ("id", 22),
            ("draft", True), ("draft", 0), ("prerelease", False), ("prerelease", 1),
            ("tag_name", "v3.3.7"), ("tag_name", None), ("published_at", "2026-12-22"),
            ("assets", []), ("assets", self.snapshot["assets"] * 2), ("assets", [None, {}]),
        ]:
            with self.subTest(field=field):
                self.invoke({**self.snapshot, field: value})
        self.invoke(b'{"id":21,"id":21}')
        self.invoke(b" " * (SNAPSHOT_LIMIT + 1))

    def test_rejects_swapped_missing_and_modified_attachments(self):
        for index in (0, 1):
            for field, bad in [
                ("name", "other.apk"), ("state", "starter"), ("digest", None),
                ("digest", "sha256:" + "0" * 64), ("size", 1), ("size", True),
                ("browser_download_url", "https://example.org/some.apk"),
            ]:
                record = deepcopy(self.snapshot)
                record["assets"][index][field] = bad
                with self.subTest(asset=index, field=field):
                    self.invoke(record)
        record = deepcopy(self.snapshot)
        record["assets"][1] = record["assets"][0]
        self.invoke(record)

    def test_rejects_stale_build_and_unusable_source_commit(self):
        self.invoke(self.snapshot, "--after-code", "2026122201")
        self.invoke(self.snapshot, "--source-commit", "abc123")
