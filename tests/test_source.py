from dataclasses import replace
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from tools.check_manifest import InvalidRelease, validate
from tools.check_source import SOURCE_REF, check_source, fetch_source, git, main
from tests.samples import candidate


class SourceTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        git(self.root, "init", "-q")
        app = self.root / "app"
        app.mkdir()
        self.gradle = app / "build.gradle"
        self.gradle.write_text(
            'def appVersionCodeValue = (envVersionCode != null)\n'
            '    ? Integer.parseInt(envVersionCode)\n'
            '    : 2026122201\n'
            'def appVersionNameValue = "3.3.7-beta.10"\n', encoding="utf-8")
        self.commit()
        self.release = replace(validate(candidate()), source_commit=self.rev())

    def commit(self):
        git(self.root, "add", "app/build.gradle")
        git(self.root, "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
            "-c", "commit.gpgsign=false", "commit", "-qm", "test")

    def rev(self):
        return git(self.root, "rev-parse", "HEAD").decode("ascii").strip()

    def test_fetch_uses_only_source_beta_and_does_not_change_distribution_head(self):
        git(self.root, "branch", "beta")
        dist = self.root / "distribution"
        dist.mkdir()
        git(dist, "init", "-q", "-b", "main")
        git(dist, "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
            "-c", "commit.gpgsign=false", "commit", "--allow-empty", "-qm", "distribution")
        before = git(dist, "rev-parse", "HEAD")
        with patch("tools.check_source.SOURCE_URL", str(self.root)):
            self.assertEqual(SOURCE_REF, fetch_source(dist))
        check_source(self.release, SOURCE_REF, dist)
        with self.assertRaises(InvalidRelease):
            check_source(self.release, "HEAD", dist)
        self.assertEqual(before, git(dist, "rev-parse", "HEAD"))
        self.assertFalse((dist / "app").exists())
        self.assertEqual(b"", git(dist, "tag", "--list"))

    def test_pause_works_offline(self):
        with patch("sys.argv", ["check_source", "--fetch"]), \
                patch("tools.check_source.load_manifest", return_value=None), \
                patch("tools.check_source.fetch_source") as fetch:
            self.assertEqual(0, main())
            fetch.assert_not_called()

    def test_checks_source_commit_not_working_tree_or_latest_version(self):
        self.gradle.write_text("def appVersionCodeValue = 1\n", encoding="utf-8")
        self.commit()
        check_source(self.release, "HEAD", self.root)
        with self.assertRaises(InvalidRelease):
            check_source(replace(self.release, source_commit=self.rev()), "HEAD", self.root)

    def test_rejects_version_mismatch(self):
        for change in (dict(version_code=1), dict(version_name="3.3.7-rc.1")):
            with self.subTest(change=change), self.assertRaises(InvalidRelease):
                check_source(replace(self.release, **change), "HEAD", self.root)

    def test_rejects_unreachable_commit_even_when_the_version_matches(self):
        earlier = self.rev()
        with self.gradle.open("a", encoding="utf-8") as stream:
            stream.write("// next build\n")
        self.commit()
        with self.assertRaisesRegex(InvalidRelease, "不包含"):
            check_source(replace(self.release, source_commit=self.rev()), earlier, self.root)

    def test_rejects_missing_commit_and_tree_object(self):
        tree = git(self.root, "rev-parse", "HEAD^{tree}").decode("ascii").strip()
        with self.assertRaises(InvalidRelease):
            check_source(replace(self.release, source_commit=tree), "HEAD", self.root)
        with self.assertRaises(subprocess.CalledProcessError):
            check_source(replace(self.release, source_commit="0" * 40), "HEAD", self.root)
