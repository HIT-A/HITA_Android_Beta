import io
import json
import os
import subprocess
import sys
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from tests.samples import candidate, paused
from tools.check_apk import (
    SIGNER_SHA256, SUMS, check_apk, check_files, check_metadata, check_signer, main,
)
from tools.check_manifest import InvalidRelease, validate


REPORT = (
    "Verifies\nVerified using v2 scheme (APK Signature Scheme v2): true\n"
    "Number of signers: 1\n"
    f"Signer #1 certificate SHA-256 digest: {SIGNER_SHA256}\n"
)
XML = "  E: manifest (line=2)\n      E: application (line=15)\n"


def badging(release):
    return ("package: name='cn.limpu.hita' "
            f"versionCode='{release.version_code}' versionName='{release.version_name}' "
            "platformBuildVersionCode='36'\n")


class ApkTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory(prefix="公测 & ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.sdk = self.root / "Build Tools"
        (self.sdk / "lib").mkdir(parents=True)
        (self.sdk / "lib/apksigner.jar").touch()
        (self.sdk / ("aapt2.exe" if os.name == "nt" else "aapt2")).touch()
        self.prepare(candidate())

    def prepare(self, document):
        self.release = validate(document)
        self.manifest = self.root / "candidate.json"
        self.manifest.write_text(json.dumps(document), encoding="utf-8")
        self.apk = self.root / self.release.filename
        self.apk.write_bytes(b"sample artifact")
        self.sums = self.root / SUMS
        self.line = f"{self.release.sha256}  {self.release.filename}".encode("ascii")
        self.sums.write_bytes(self.line + b"\n")

    def invoke(self):
        args = ["check_apk", str(self.manifest), "--assets", str(self.root),
                "--build-tools", str(self.sdk), "--after-code", "2026121601"]
        with patch.object(sys, "argv", args), redirect_stderr(io.StringIO()), redirect_stdout(io.StringIO()):
            return main()

    @patch("tools.check_apk.shutil.which", return_value="java")
    @patch("tools.check_apk.subprocess.run")
    def test_cli_checks_beta_and_rc_without_modifying_files(self, run, _java):
        for version in ["3.3.7-beta.10", "3.3.7-rc.1"]:
            self.apk.unlink()
            self.prepare(candidate(version))
            before = {f: f.read_bytes() for f in self.root.iterdir() if f.is_file()}
            run.reset_mock()
            run.side_effect = [
                subprocess.CompletedProcess([], 0, stdout=out)
                for out in (REPORT, badging(self.release), XML)
            ]
            self.assertEqual(self.invoke(), 0)
            self.assertEqual(run.call_count, 3)
            for call in run.call_args_list:
                self.assertEqual(call.args[0][-1], str(self.apk.resolve()))
                self.assertTrue(call.kwargs["check"])
                self.assertFalse(call.kwargs.get("shell"))
                self.assertGreater(call.kwargs["timeout"], 0)
            self.assertIn("verify", run.call_args_list[0].args[0])
            self.assertEqual(before, {f: f.read_bytes() for f in self.root.iterdir() if f.is_file()})

    @patch("tools.check_apk.subprocess.run")
    def test_paused_or_old_candidate_never_reaches_sdk(self, run):
        old = candidate()
        old["release"]["versionCode"] = 2026121601
        for document in (old, paused()):
            self.manifest.write_text(json.dumps(document), encoding="utf-8")
            self.assertEqual(self.invoke(), 1)
        run.assert_not_called()

    def test_unique_exact_file_names(self):
        extra = self.root / "other.APK"
        extra.touch()
        with self.assertRaises(InvalidRelease):
            check_files(self.release, self.root)
        extra.unlink()
        self.apk.rename(self.root / "HITA_diag.apk")
        with self.assertRaises(InvalidRelease):
            check_files(self.release, self.root)

    def test_sums_accepts_crlf_but_rejects_extra_lines_and_indirection(self):
        for suffix in [b"", b"\n", b"\r\n"]:
            self.sums.write_bytes(self.line + suffix)
            self.assertEqual(check_files(self.release, self.root), self.apk.resolve())
        for invalid in [
            b"", self.line.upper(), self.line + b"\n" + self.line, self.line.replace(b"  ", b"  ../"),
            b"\xef\xbb\xbf" + self.line, b"0" * 1025, self.line + b" ",
        ]:
            self.sums.write_bytes(invalid)
            with self.assertRaises(InvalidRelease):
                check_files(self.release, self.root)

    def test_detects_truncation_and_equal_size_replacement(self):
        for content, error in [(b"short", "字节数"), (b"sample artifacT", "SHA-256")]:
            self.apk.write_bytes(content)
            with self.assertRaisesRegex(InvalidRelease, error):
                check_files(self.release, self.root)

    def test_certificate_cannot_be_substituted_or_ambiguous(self):
        check_signer(REPORT)
        check_signer(REPORT.replace("v2", "v3"))
        for bad in [
            "", REPORT.replace(SIGNER_SHA256, "0" * 64), REPORT.replace("true", "false"),
            REPORT.replace("signers: 1", "signers: 2"), REPORT + REPORT, REPORT.replace("v2", "v1"),
        ]:
            with self.assertRaises(InvalidRelease):
                check_signer(bad)

    def test_rejects_other_builds_and_invalid_manifest_flags(self):
        report = badging(self.release)
        for bad in [
            "", report + report, report.replace("hita", "hita.diag"),
            report.replace(self.release.version_name, "3.3.7"),
            report.replace(str(self.release.version_code), "9999"),
            report.rstrip() + " split='lang'", report + "application-debuggable\n",
        ]:
            with self.assertRaises(InvalidRelease):
                check_metadata(self.release, bad, XML)
        for flag in ["testOnly", "debuggable", "versionCodeMajor", "isSplitRequired"]:
            prefix = XML + f"        A: http://schemas.android.com/apk/res/android:{flag}(0x0101000f)="
            check_metadata(self.release, report, prefix + "false")
            for value in ("true", "1", "@0x7f000001"):
                with self.assertRaisesRegex(InvalidRelease, flag):
                    check_metadata(self.release, report, prefix + value)
        with self.assertRaises(InvalidRelease):
            check_metadata(self.release, report, "")

    @patch("tools.check_apk.shutil.which", return_value="java")
    @patch("tools.check_apk.subprocess.run")
    def test_tool_errors_never_mean_success(self, run, _java):
        for err in [subprocess.CalledProcessError(1, "java", output=REPORT),
                    subprocess.TimeoutExpired("java", 60), FileNotFoundError()]:
            run.side_effect = err
            self.assertEqual(self.invoke(), 1)
        with self.assertRaisesRegex(InvalidRelease, "Build Tools"):
            check_apk(self.release, self.root, self.root / "missing")
