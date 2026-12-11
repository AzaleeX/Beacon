"""Tests of release.py: python3 -m unittest discover -s .github/scripts"""

import unittest

from release import Entry, Version, classify, next_version, parse_entry, render_entry


def v(text):
    return Version.parse(text)


class VersionTest(unittest.TestCase):

    def test_orders_like_semver(self):
        ordered = ["1.0.0-alpha.1", "1.0.0-alpha.2", "1.0.0-beta.1", "1.0.0-rc.1", "1.0.0", "1.0.1", "1.1.0", "2.0.0"]
        self.assertEqual(ordered, [str(x) for x in sorted(v(t) for t in reversed(ordered))])
        self.assertLess(v("1.0.0-rc.2"), v("1.0.0-rc.10"), "numeric identifiers compare as numbers")

    def test_rejects_what_is_not_semver(self):
        for bad in ("1.0", "1.0.0.0", "01.0.0", "1.0.0-", "latest"):
            with self.assertRaises(Exception, msg=bad):
                v(bad)
        self.assertEqual("1.2.3", str(v("v1.2.3+build.5")), "a leading v and build metadata are accepted")


class NextVersionTest(unittest.TestCase):

    def test_first_release_is_the_version_in_gradle_properties(self):
        self.assertEqual("1.0.0", str(next_version(v("1.0.0"), [], "minor", None)))

    def test_bumps_from_the_newest_final_release(self):
        tags = [v("1.0.0"), v("1.1.0-beta.1")]
        self.assertEqual("1.0.1", str(next_version(v("1.0.0"), tags, "patch", None)))
        self.assertEqual("1.1.0", str(next_version(v("1.0.0"), tags, "minor", None)))
        self.assertEqual("2.0.0", str(next_version(v("1.0.0"), tags, "major", None)))

    def test_numbers_pre_releases_and_finalizes_them(self):
        tags = [v("1.0.0"), v("1.1.0-beta.1")]
        self.assertEqual("1.1.0-beta.2", str(next_version(v("1.1.0-beta.1"), tags, "minor", "beta")))
        self.assertEqual("1.1.0-rc.1", str(next_version(v("1.1.0-beta.1"), tags, "minor", "rc")))
        self.assertEqual("1.1.0", str(next_version(v("1.1.0-beta.1"), tags, "release", None)))
        with self.assertRaises(Exception):
            next_version(v("1.0.0"), [v("1.0.0")], "release", None)


class ChangelogTest(unittest.TestCase):

    def test_classifies_conventional_and_plain_commits(self):
        self.assertEqual(("Added", "Queue priorities", False), classify("feat(queue): queue priorities"))
        self.assertEqual(("Fixed", "Ghost players", True), classify("fix!: ghost players"))
        self.assertEqual("Changed", classify("chore(deps): bump netty")[0])
        self.assertIsNone(classify("docs: typo")[0])
        self.assertEqual("Removed", classify("Drop the legacy ban file")[0])
        self.assertEqual("Added", classify("Add NXS signaling")[0])

    def test_round_trips_an_entry_with_multi_line_items(self):
        body = "Summary line.\n\n### Added\n\n- One\n  continued\n- Two\n\n### Fixed\n\n- Three"
        entry = parse_entry(body)
        self.assertEqual("Summary line.", entry.summary)
        self.assertEqual(["One\n  continued", "Two"], entry.sections["Added"])
        self.assertEqual(body, render_entry(entry))
        self.assertTrue(Entry("", {}).empty)


if __name__ == "__main__":
    unittest.main()
