import io
import json
import subprocess
import sys
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from tests.samples import candidate, paused
from tools import check_repository as gate
from tools.check_manifest import InvalidRelease, validate


class RepositoryTest(unittest.TestCase):
    def test_signing_material_and_distribution_files_are_rejected(self):
        for name in [
            "app/src/main/Example.kt", "component/build.gradle", "gradlew.bat", "settings.gradle.kts",
            "dist/release.json", "backup/HITA.apk.1", "app.APK", "split.apks", "foo.aab",
            "Release.jks.bak", "store.keystore", "upload.pk8", "a.PEM", "local.properties",
            ".env", ".env.local", "signing.properties", "keystore.properties", "SHA256SUMS.txt",
        ]:
            with self.subTest(name=name), self.assertRaises(InvalidRelease):
                gate.check_file(name, b"100644", "unused")
        for mode in [b"120000", b"160000"]:
            with self.assertRaises(InvalidRelease):
                gate.check_file("tools/example", mode, "unused")

    def test_renamed_files_are_checked_without_echoing_private_values(self):
        for data in [
            b"\x00\xfa", b"PK\x03\x04", b"\xff", b"-----BEGIN " + b"RSA PRIVATE KEY-----",
            b"storePassword = dummy-value", b"keyPassword: dummy-value",
        ]:
            with patch.object(gate, "blob", return_value=data):
                with self.assertRaises(InvalidRelease) as err:
                    gate.check_file("docs/notes.md", b"100644", "unused")
                self.assertNotIn("dummy-value", str(err.exception))

    def test_stable_code_and_explicit_higher_floor_both_apply(self):
        release = validate(candidate())
        for floor in [release.version_code, release.version_code + 1]:
            with self.assertRaises(InvalidRelease):
                gate.is_new_release(release, [None], floor)
        stale = candidate()
        stale["release"]["versionCode"] = gate.STABLE_CODE
        with self.assertRaises(InvalidRelease):
            gate.is_new_release(validate(stale), [None], 1)

    def test_refuses_shallow_history_and_non_commit_references(self):
        with self.assertRaises(InvalidRelease):
            gate.previous_releases("--all")
        with patch.object(gate, "git", return_value=b"true\n"):
            with self.assertRaisesRegex(InvalidRelease, "完整"):
                gate.previous_releases("a" * 40)


class RehearsalTest(unittest.TestCase):
    """独立 Git 仓库，没有远端。只模拟网络验收的边界。"""

    def setUp(self):
        tmp = TemporaryDirectory(prefix="beta-rehearsal-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.enter_patch(patch.object(gate, "ROOT", self.root))
        self.verify = self.enter_patch(patch.object(gate, "verify_public"))
        self.git("init", "--quiet", "-b", "main")
        self.commit(paused())

    def enter_patch(self, patcher):
        self.addCleanup(patcher.stop)
        return patcher.start()

    def git(self, *args):
        return subprocess.run(
            ["git", "-c", "user.name=Offline test", "-c", "user.email=test@localhost",
             "-c", "commit.gpgSign=false", "-c", "core.hooksPath=no-hooks", *args],
            cwd=self.root, check=True, capture_output=True, text=True,
        ).stdout.strip()

    def commit(self, document):
        (self.root / "update.json").write_text(json.dumps(document), encoding="utf-8")
        self.git("add", "--", "update.json")
        self.git("commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def run_gate(self, base, success):
        args = ["check_repository", "--base", base, "--build-tools", str(self.root)]
        err = io.StringIO()
        with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()), redirect_stderr(err):
            self.assertEqual(gate.main(), 0 if success else 1, err.getvalue())
        return err.getvalue()

    def test_enable_unchanged_pause_stale_then_new_rc(self):
        initial = self.git("rev-parse", "HEAD")
        first = candidate()
        active = self.commit(first)
        self.run_gate(initial, success=True)
        self.verify.assert_called_once_with(validate(first), self.root)
        self.verify.reset_mock()
        self.run_gate(active, success=True)

        stopped = self.commit(paused())
        self.run_gate(active, success=True)
        self.commit(first)
        self.assertIn("versionCode", self.run_gate(stopped, success=False))
        reuse = candidate()
        reuse["release"]["versionCode"] += 1
        self.commit(reuse)
        self.assertIn("标签", self.run_gate(stopped, success=False))
        self.verify.assert_not_called()

        next_rc = candidate("3.3.7-rc.1")
        next_rc["release"]["versionCode"] += 1
        self.commit(next_rc)
        self.run_gate(stopped, success=True)
        self.verify.assert_called_once_with(validate(next_rc), self.root)

    def test_unavailable_asset_blocks_recommendation_but_never_stop(self):
        base = self.git("rev-parse", "HEAD")
        self.verify.side_effect = InvalidRelease("预发布不可用")
        active = self.commit(candidate())
        self.assertIn("预发布不可用", self.run_gate(base, success=False))
        self.commit(paused())
        self.run_gate(active, success=True)
        self.verify.assert_called_once()

    def test_unlisted_binary_and_large_text_stay_blocked(self):
        path = self.root / "test.txt"
        for data in [b"wOF2\x00sample", b"x" * (gate.TEXT_LIMIT + 1)]:
            path.write_bytes(data)
            self.git("add", "--", "test.txt")
            with self.assertRaisesRegex(InvalidRelease, "test.txt"):
                gate.check_index()

    def test_staged_manifest_is_checked_even_when_worktree_is_paused(self):
        path = self.root / "update.json"
        path.write_text("{}", encoding="utf-8")
        self.git("add", "--", "update.json")
        path.write_text(json.dumps(paused()), encoding="utf-8")
        self.run_gate(self.git("rev-parse", "HEAD"), success=False)

    def test_forced_add_is_rejected_even_while_paused(self):
        (self.root / "test.APK").write_bytes(b"dummy")
        self.git("add", "-f", "--", "test.APK")
        self.assertIn("test.APK", self.run_gate(self.git("rev-parse", "HEAD"), success=False))
        self.verify.assert_not_called()
