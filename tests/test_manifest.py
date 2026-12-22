import json
import subprocess
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from tests.samples import candidate, paused
from tools.check_manifest import (
    DEFAULT_MANIFEST, MANIFEST_LIMIT, ROOT, InvalidRelease, load_manifest, require_newer, validate,
)


class ManifestTest(unittest.TestCase):
    def test_checked_in_manifest_and_documented_stop_procedure(self):
        load_manifest(DEFAULT_MANIFEST)
        doc = (ROOT / "docs/manifest.md").read_text(encoding="utf-8")
        example = doc.split("```json\n", 1)[1].split("\n```", 1)[0]
        self.assertEqual(json.loads(example), paused())
        self.assertIsNone(validate(paused()))

    def test_beta_and_rc_resolve_to_exact_attachments(self):
        for version in ["3.3.6-beta.1", "3.3.7-beta.10", "4.0.0-rc.3"]:
            with self.subTest(version=version):
                document = candidate(version)
                release = validate(document)
                self.assertEqual(release.version_name, version)
                self.assertEqual(release.tag, "v" + version)
                self.assertEqual(release.filename, f"HITA_v{version}.apk")
                self.assertEqual(release.download_url, document["release"]["downloadUrl"])

    def test_channel_package_and_protocol_are_not_interchangeable(self):
        for field, bad in [
            ("channel", "stable"), ("channel", "rc"), ("channel", None),
            ("applicationId", "cn.limpu.hita.diag"), ("applicationId", "cn.limpu.hita.beta"),
            ("schemaVersion", 2), ("schemaVersion", True), ("schemaVersion", 1.0),
            ("enabled", 0), ("enabled", "false"), ("enabled", None),
        ]:
            with self.subTest(field=field, bad=bad), self.assertRaises(InvalidRelease):
                validate({**paused(), field: bad})

    def test_cannot_pause_without_clearing_the_release_or_enable_an_empty_one(self):
        with self.assertRaises(InvalidRelease):
            validate({**candidate(), "enabled": False})
        for bad in [None, {}, [], "", False]:
            with self.subTest(bad=bad), self.assertRaises(InvalidRelease):
                validate({**paused(), "enabled": True, "release": bad})

    def test_required_and_unknown_fields(self):
        for scope in ("top", "release"):
            fields = candidate() if scope == "top" else candidate()["release"]
            for key in [*fields, "unknown"]:
                with self.subTest(scope=scope, key=key), self.assertRaises(InvalidRelease):
                    document = candidate()
                    target = document if scope == "top" else document["release"]
                    if key == "unknown":
                        target[key] = None
                    else:
                        del target[key]
                    validate(document)

    def test_only_canonical_beta_and_rc_are_allowed(self):
        for version in [
            "3.3.7", "3.3.7-release", "3.3.7-alpha.1", "3.3.7-dev.1", "v3.3.7-beta.1",
            "3.3.7-BETA.1", "3.3.7-beta.0", "3.3.7-rc.01", "03.3.7-beta.1", "3.3-beta.1",
            "3.3.7-beta.２", "3.3.7-rc.1+build", "3.3.7-rc.1\n", "3.3.7-rc.1000000000",
        ]:
            with self.subTest(version=version), self.assertRaisesRegex(InvalidRelease, "versionName"):
                validate(candidate(version))

    def test_rejects_wrong_tag_filename_repository_and_extra_url_components(self):
        url = candidate()["release"]["downloadUrl"]
        for bad in [
            None, url.replace("https:", "http:"), url + "?download=1", url + "#fragment",
            url.replace("_Beta", ""), url.replace("github.com/", "github.com.example/"),
            url.replace("beta.10/", "rc.1/"), url.replace("beta.10.apk", "beta.2.apk"),
            url.replace(".apk", "_diag.apk"), url.replace("/HITA_v", "/../HITA_v"),
            url.replace("/download/", "/download%2F"), url + "\n",
        ]:
            with self.subTest(url=bad), self.assertRaisesRegex(InvalidRelease, "downloadUrl"):
                document = candidate()
                document["release"]["downloadUrl"] = bad
                validate(document)

    def test_version_code_and_size_are_positive_integers(self):
        for field in ["sizeBytes", "versionCode"]:
            for bad in [True, False, None, 0, -1, 1.5, "1", 2**31]:
                with self.subTest(field=field, bad=bad), self.assertRaisesRegex(InvalidRelease, field):
                    document = candidate()
                    document["release"][field] = bad
                    validate(document)

    def test_hash_commit_and_date_are_strict(self):
        for field, bad in [
            ("sha256", "a" * 63), ("sha256", "Z" * 64), ("sha256", "0" * 64 + "\n"),
            ("sourceCommit", "e0ff923"), ("sourceCommit", "X" * 40),
            ("publishedAt", "2026-02-29T08:30:00Z"), ("publishedAt", "2026-12-22T24:00:00Z"),
            ("publishedAt", "2026-12-22T00:00:00+00:00"), ("publishedAt", None),
        ]:
            with self.subTest(field=field, bad=bad), self.assertRaisesRegex(InvalidRelease, field):
                document = candidate()
                document["release"][field] = bad
                validate(document)

    def test_requires_a_new_build_across_channels(self):
        release = validate(candidate())
        self.assertIs(require_newer(release, release.version_code - 1), release)
        for code in [0, True, release.version_code, release.version_code + 1]:
            with self.subTest(code=code), self.assertRaises(InvalidRelease):
                require_newer(release, code)
        with self.assertRaises(InvalidRelease):
            require_newer(None, 1)


class ManifestInputTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "公测 样本.json"

    def test_duplicate_fields_are_rejected_even_in_nested_objects(self):
        good = json.dumps(candidate())
        for bad in [
            good.replace("{", '{"enabled":false,', 1),
            good.replace('"versionCode":', '"versionCode":1,"versionCode":'),
        ]:
            with self.subTest(json=bad), self.assertRaisesRegex(InvalidRelease, "重复"):
                self.path.write_text(bad, encoding="utf-8")
                load_manifest(self.path)

    def test_invalid_input_cannot_be_interpreted_as_paused(self):
        for bad in [
            b"", b"[]", b"null", b"\xff", b"\xef\xbb\xbf{}", b'{"x":NaN}', b"[" * 3000,
            b'{"x":Infinity}', b" " * MANIFEST_LIMIT + b"{}", b"<html>login</html>",
        ]:
            with self.subTest(size=len(bad)), self.assertRaises(InvalidRelease):
                self.path.write_bytes(bad)
                load_manifest(self.path)
        with self.assertRaises(InvalidRelease):
            load_manifest(self.path.parent)

    def test_cli_exit_codes_and_no_file_mutation(self):
        for document, mode, expected in [
            (paused(), ["--require-paused"], 0), (candidate(), ["--require-paused"], 1),
            (paused(), ["--after-code", "2026121601"], 1),
            (candidate(), ["--after-code", "2026121601"], 0),
            (candidate(), ["--after-code", "2026122201"], 1),
        ]:
            with self.subTest(mode=mode, expected=expected):
                before = json.dumps(document).encode("utf-8")
                self.path.write_bytes(before)
                result = subprocess.run(
                    [sys.executable, "-B", "-X", "utf8", str(ROOT / "tools/check_manifest.py"),
                     str(self.path), *mode],
                    cwd=self.path.parent, capture_output=True, timeout=10,
                )
                self.assertEqual(result.returncode, expected, result.stderr)
                self.assertNotIn(b"Traceback", result.stderr)
                self.assertEqual(self.path.read_bytes(), before)


if __name__ == "__main__":
    unittest.main()
