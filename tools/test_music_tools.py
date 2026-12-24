"""Tests for Music Tools (python3 tools/test_music_tools.py; tools/dev/check.sh runs them). WinSCP and
ssh are small made-up programs here: what they print comes from files the tests write."""
import os
import stat
import sys
import tempfile
import time
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import music_fix  # noqa: E402
import music_tools  # noqa: E402

WINSCP = """#!/usr/bin/env python3
import json, os, sys
here = os.path.dirname(os.path.abspath(__file__))
script = open(sys.argv[1].split("=", 1)[1], encoding="utf-8").read()
line = next(l for l in script.splitlines() if l.startswith("synchronize"))
with open(os.path.join(here, "ran.txt"), "a") as f:
    f.write(line + "\\n")
if "-preview" in line:
    print(open(os.path.join(here, "preview.txt")).read())
"""


class UploadTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.winscp = self.program("winscp", WINSCP)
        self.tools = music_tools.Tools()
        self.tools.settings = dict(music_tools.DEFAULTS, local=self.dir.name, site="nas", remote="/music",
                                   winscp=self.winscp, ssh="me@nas")

    def program(self, name, text):
        path = os.path.join(self.dir.name, name)
        with open(path, "w") as f:
            f.write(text)
        os.chmod(path, os.stat(path).st_mode | stat.S_IXUSR)
        return path

    def server_would(self, *lines):
        with open(os.path.join(self.dir.name, "preview.txt"), "w") as f:
            f.write("\n".join(lines))

    def wait(self, job):
        for _ in range(500):
            if job.state != "running":
                return job
            time.sleep(0.01)
        self.fail("the job never finished")

    def ran(self):
        """The upload's own command (the last one run)."""
        with open(os.path.join(self.dir.name, "ran.txt")) as f:
            return f.read().splitlines()[-1]

    def test_deletes_only_what_was_shown(self):
        self.server_would("Orphan remote file /music/A/1.flac")
        self.wait(self.tools.start_preview(False))
        self.assertEqual(["A/1.flac"], self.tools.preview["gone"])
        self.server_would("Orphan remote file /music/A/1.flac", "Orphan remote file /music/B/2.flac")
        job = self.wait(self.tools.start_upload())
        self.assertEqual("failed", job.state)
        self.assertIn("1 more file", job.message)
        self.assertIn("-preview", self.ran())  # it only compared
        # Seen now: the same upload goes on.
        job = self.wait(self.tools.start_upload())
        self.assertEqual("done", job.state, job.message)
        self.assertIn("-delete", self.ran())
        self.assertNotIn("-preview", self.ran())

    def test_a_list_it_cant_read_deletes_nothing(self):
        self.server_would("Verwaiste Datei /music/A/1.flac")
        self.wait(self.tools.start_preview(False))
        self.assertTrue(self.tools.preview["unread"])
        self.assertFalse(self.tools.preview["nothing"])
        job = self.wait(self.tools.start_upload())
        self.assertEqual("done", job.state, job.message)
        self.assertNotIn("-delete", self.ran())
        self.assertIn("Nothing was deleted", job.message)

    def test_lines_it_cant_read_are_shown_before_anything_is_deleted(self):
        self.server_would("Orphan remote file /music/A/1.flac")
        self.wait(self.tools.start_preview(False))
        self.assertEqual([], self.tools.preview["lines"])
        self.server_would("Orphan remote file /music/A/1.flac", "Verwaiste Datei /music/B/2.flac")
        job = self.wait(self.tools.start_upload())
        self.assertEqual("failed", job.state)
        self.assertIn("-preview", self.ran())  # it only compared
        self.assertEqual(["Verwaiste Datei /music/B/2.flac"], self.tools.preview["lines"])
        self.assertEqual("done", self.wait(self.tools.start_upload()).state)

    def server_check(self, text, code):
        ssh = self.program("ssh", f"#!/bin/sh\necho '{text}'\nexit {code}\n")
        with mock.patch.object(music_tools, "find_ssh", lambda: ssh):
            return self.wait(self.tools.start_server_check())

    def test_server_check(self):
        self.assertEqual("done", self.server_check("Checked 3 music files in 1 new folder: all follow the format.", 0).state)
        found = self.server_check("Checked 3 music files: 1 folder has 2 problems (names).", 1)
        self.assertEqual("done", found.state)
        self.assertIn("found music to fix", found.message)
        broken = self.server_check("Not a folder: /home/me/Music", 1)
        self.assertEqual("failed", broken.state)
        self.assertIn("didn't finish", broken.message)


class RenameTest(unittest.TestCase):
    def test_a_failed_rename_keeps_the_folders_name(self):
        with tempfile.TemporaryDirectory() as root:
            os.makedirs(os.path.join(root, "Artist", "album"))
            lib = music_fix.Library.__new__(music_fix.Library)
            lib.root = root
            real = os.rename

            def rename(src, dst):
                if dst.endswith("Album"):
                    raise PermissionError(13, "Access is denied")
                real(src, dst)
            with mock.patch.object(music_fix.os, "rename", rename), self.assertRaises(music_fix.FixError):
                lib.rename_folder(os.path.join("Artist", "album"), "Album", [])
            self.assertEqual(["album"], os.listdir(os.path.join(root, "Artist")))


if __name__ == "__main__":
    unittest.main()
