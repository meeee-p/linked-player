"""Tests for Music Tools (python3 tools/test_music_tools.py; tools/dev/check.sh runs them). WinSCP and
ssh are small made-up programs here: what they print comes from files the tests write."""
import hashlib
import os
import stat
import sys
import tempfile
import time
import unicodedata
import unittest
import urllib.parse
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import music_fix  # noqa: E402
import music_tools  # noqa: E402
import sd_card  # noqa: E402

WINSCP = """#!/usr/bin/env python3
import json, os, sys
here = os.path.dirname(os.path.abspath(__file__))
script = open(sys.argv[1].split("=", 1)[1], encoding="utf-8").read()
if os.path.exists(os.path.join(here, "locked.txt")):  # what the real 6.7.2 says
    print("Authenticating with public key \\"me\\".")
    print("Passphrase for key 'me': Credentials were not specified.")
    sys.exit(1)
for l in script.splitlines():
    if l.startswith("call "):  # what the real one does: the server's shell runs it
        import subprocess
        print("Session started.")
        sys.stdout.flush()
        subprocess.run(["sh", "-c", l[5:]])
        if os.path.exists(os.path.join(here, "cut.txt")):
            sys.exit(1)
    if l.startswith("get "):
        import re, shutil
        src, dst = [x.replace('""', '"') for x in re.findall(r'"((?:[^"]|"")*)"', l)]
        name = os.path.basename(src)
        if os.path.exists(src):  # when it isn't there, the real one says so and still ends well
            shutil.copy2(src, dst)
            print(name + " | 1 B | 0.0 KB/s | binary | 100%")
line = next((l for l in script.splitlines() if l.startswith("synchronize")), None)
if line is None:
    sys.exit(0)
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

    def test_a_locked_key_is_told(self):
        self.program("locked.txt", "")
        job = self.wait(self.tools.start_preview(False))
        self.assertEqual(("failed", {"locked": True}), (job.state, job.result))
        self.assertIn("key is locked", job.message)
        os.remove(os.path.join(self.dir.name, "locked.txt"))
        self.server_would("")
        self.assertEqual("done", self.wait(self.tools.start_preview(False)).state)

    def test_another_failure_isnt_called_a_locked_key(self):
        self.program("winscp", "#!/bin/sh\necho 'Host does not exist.'\nexit 1\n")
        job = self.wait(self.tools.start_preview(False))
        self.assertEqual(("failed", None), (job.state, job.result))
        self.assertIn("couldn't connect", job.message)

    def test_unlocking_opens_pageant_with_the_sites_key(self):
        key, other = self.program("my key é.ppk", ""), self.program("other.ppk", "")
        s = self.tools.settings = dict(self.tools.settings, site="Home/Music server")
        with self.assertRaises(music_tools.music_fix.FixError), mock.patch.object(music_tools, "find_pageant", lambda s: ""):
            music_tools.unlock_key(s)
        os.mkdir(os.path.join(self.dir.name, "PuTTY"))
        pageant = self.program(os.path.join("PuTTY", "pageant.exe"), "")
        with mock.patch.object(music_tools.subprocess, "Popen") as run:
            self.assertFalse(music_tools.unlock_key(s))  # no site, no key chosen: the page asks which one
            run.assert_not_called()
            self.assertTrue(music_tools.unlock_key(dict(s, key=other)))
            run.assert_called_with([pageant, other])
            with open(os.path.join(self.dir.name, "WinSCP.ini"), "w", encoding="utf-8-sig") as f:
                f.write("[Configuration]\nx=1\n[Sessions\\Other]\nPublicKeyFile=" + other
                        + "\n[Sessions\\Home/Music%20server]\nHostName=nas\nPublicKeyFile=%EF%BB%BF"
                        + urllib.parse.quote(key, safe=":") + "\n")
            self.assertTrue(music_tools.unlock_key(dict(s, key=other)))
            run.assert_called_with([pageant, key])  # what the site uses goes first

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


def flac(sound, title="", padding=100):
    """A FLAC file as far as the tools look: the sound's fingerprint, a tag and some "sound"."""
    info = b"\x10\x00" * 2 + bytes(6) + b"\x0a\xc4\x42\xf0" + bytes(4) + hashlib.md5(sound.encode()).digest()
    tag = title.encode().ljust(padding, b"\0")
    return (b"fLaC" + b"\x00" + len(info).to_bytes(3, "big") + info + b"\x84" + len(tag).to_bytes(3, "big") + tag
            + (sound.encode() * 50))


class CardTest(unittest.TestCase):
    OLD, NEW = 1_600_000_000, 1_700_000_000

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        for name in ("server's [music] 100%", "pc", "card", "bin"):
            os.mkdir(os.path.join(self.dir.name, name))
        self.server, self.pc, self.card = (os.path.join(self.dir.name, n) for n in ("server's [music] 100%", "pc", "card"))
        winscp = os.path.join(self.dir.name, "bin", "winscp")
        with open(winscp, "w") as f:
            f.write(WINSCP)
        os.chmod(winscp, 0o755)
        self.log = os.path.join(self.dir.name, "log", "card.txt")
        for name, value in (("CARD_LOG", self.log), ("DATA_DIR", os.path.dirname(self.log)),
                            ("CARD_CHOICE", os.path.join(self.dir.name, "log", "choice.json"))):
            patch = mock.patch.object(music_tools, name, value)
            patch.start()
            self.addCleanup(patch.stop)
        self.tools = music_tools.Tools()
        self.tools.settings = dict(music_tools.DEFAULTS, local=self.pc, site="nas", remote=self.server,
                                   winscp=winscp, card=self.card)

    def put(self, root, rel, data, when=OLD):
        path = os.path.join(root, *rel.split("/"))
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(data)
        os.utime(path, (when, when))

    def both(self, rel, data, when=OLD):
        self.put(self.server, rel, data, when)
        self.put(self.pc, rel, data, when)

    def files(self, root):
        out = {}
        for folder, _, names in os.walk(root):
            for n in names:
                with open(os.path.join(folder, n), "rb") as f:
                    out[os.path.relpath(os.path.join(folder, n), root).replace(os.sep, "/")] = f.read()
        return out

    def folders(self, root):
        return {os.path.relpath(os.path.join(f, d), root).replace(os.sep, "/") for f, dirs, _ in os.walk(root) for d in dirs}

    def run_job(self, start, *args, state="done"):
        job = start(*args)
        for _ in range(2000):
            if job.state != "running":
                break
            time.sleep(0.005)
        self.assertEqual(state, job.state, job.message + "\n" + "\n".join(job.lines))
        return job

    def compare(self, *args):
        self.run_job(self.tools.start_card_compare, *args)
        return self.tools.card["plan"]

    def update(self, state="done"):
        return self.run_job(self.tools.start_card_update, state=state)

    def assert_same(self):
        self.assertEqual(self.files(self.server), self.files(self.card))
        self.assertEqual(self.folders(self.server), self.folders(self.card))  # no empty ones left either

    def test_songs_in_other_folders_are_moved_not_copied(self):
        for n in range(1, 4):
            self.both(f"Björk/1997 - Homogénic/0{n} - Song {n}.flac", flac(f"b{n}"))
            self.put(self.card, f"Music/bjork homogenic/{n} song {n}.flac", flac(f"b{n}"), self.NEW)
        self.both("Björk/1997 - Homogénic/cover.jpg", b"picture")
        self.put(self.card, "Music/bjork homogenic/cover.jpg", b"picture", self.NEW)
        plan = self.compare()
        self.assertEqual((4, [], []), (len(plan.moves), plan.copies, plan.extras))
        self.update()
        self.assert_same()
        self.assertTrue(self.tools.card["plan"].matches)
        with open(self.log, encoding="utf-8") as f:
            self.assertEqual(4, f.read().count(" I card: moved "))

    def test_another_song_with_the_same_size_and_time_isnt_taken_for_it(self):
        self.put(self.server, "A/2001 - X/01 - One.flac", flac("s1"))
        self.both("A/2001 - X/02 - Two.flac", flac("s2"))
        self.both("A/2001 - X/03 - Three.flac", flac("s3"))
        self.both("A/2001 - X/cover.jpg", b"pic 1")
        self.both("B/2002 - Y/cover.jpg", b"pic 2")
        self.put(self.card, "old/3.flac", flac("s3"))
        self.put(self.card, "old/cover.jpg", b"pic 2")
        self.assertEqual([("old/3.flac", "A/2001 - X/03 - Three.flac"), ("old/cover.jpg", "B/2002 - Y/cover.jpg")],
                         self.compare().moves)
        self.update()
        self.assert_same()

    def test_a_song_with_older_tags_is_moved_and_replaced(self):
        self.both("A/2001 - X/01 - One.flac", flac("one", "new tags", 300), self.NEW)
        self.put(self.card, "stuff/one.flac", flac("one", "old"))
        plan = self.compare()
        self.assertEqual([("stuff/one.flac", "A/2001 - X/01 - One.flac")], plan.moves)
        self.assertEqual((["A/2001 - X/01 - One.flac"], []), (plan.changed, plan.extras))
        self.update()
        self.assert_same()

    def test_a_tag_change_that_keeps_the_size_is_noticed(self):
        self.both("A/2001 - X/01 - One.flac", flac("one", "Right"), self.NEW)
        self.put(self.card, "A/2001 - X/01 - One.flac", flac("one", "Wrong"))
        self.assertEqual(["A/2001 - X/01 - One.flac"], self.compare().changed)
        self.update()
        self.assert_same()

    def test_the_same_file_with_another_time_is_left_alone(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.card, "A/2001 - X/01 - One.flac", flac("one"), self.NEW)
        self.assertTrue(self.compare().matches)

    def test_songs_that_swapped_places(self):
        for n, other in ((1, 2), (2, 3), (3, 1)):
            self.both(f"A/2001 - X/0{n} - T.flac", flac(f"song {n}"))
            self.put(self.card, f"A/2001 - X/0{n} - T.flac", flac(f"song {other}"), self.NEW)
        plan = self.compare()
        self.assertEqual((3, [], []), (len(plan.moves), plan.copies, plan.extras))
        self.update()
        self.assert_same()

    def test_capitals_and_accents_in_names_are_put_right(self):
        name = "Sigur Rós/1999 - Ágætis Byrjun/01 - Intro.flac"
        self.both(name, flac("intro"))
        self.both("Sigur Rós/2002 - ( )/01 - Vaka.flac", flac("vaka"))
        old = unicodedata.normalize("NFD", "sigur rós/1999 - ágætis byrjun/01 - intro.flac")
        self.put(self.card, old, flac("intro"))
        self.put(self.card, unicodedata.normalize("NFD", "sigur rós/2002 - ( )/01 - Vaka.flac"), flac("vaka"))
        self.assertEqual([], self.compare().copies)
        self.update()
        self.assert_same()

    def test_missing_songs_come_from_the_pc_or_else_the_server(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.server, "A/2001 - X/02 - What's [this] 50%.flac", flac("two"))
        # Changed here since the upload: the server's own copy is the right one.
        self.put(self.server, "A/2001 - X/03 - Three.flac", flac("three", "aaa"))
        self.put(self.pc, "A/2001 - X/03 - Three.flac", flac("three", "bbb"), self.NEW)
        self.put(self.pc, "A/2001 - X/04 - Not uploaded.flac", flac("four"))
        plan = self.compare()
        self.assertEqual((3, 1), (len(self.tools.chosen(plan)), len(set(plan.on_pc) - plan.pc_only)))
        self.assertEqual(2, self.tools.card["view"]["downloads"])
        self.update()
        self.assert_same()
        self.assertTrue(self.tools.card["plan"].matches)

    def test_a_locked_key_is_told(self):
        self.put(self.server, "A/2001 - X/01 - One.flac", flac("one"))
        locked = os.path.join(self.dir.name, "bin", "locked.txt")
        open(locked, "w").close()
        self.assertEqual({"locked": True}, self.run_job(self.tools.start_card_compare, state="failed").result)
        os.remove(locked)
        self.compare()
        open(locked, "w").close()  # Pageant was closed in between
        job = self.update("failed")
        self.assertEqual({"locked": True}, job.result)
        self.assertIn("0 copied. 1 file didn't work. Your server key is locked", job.message)
        os.remove(locked)
        self.update()  # what was compared is still there, so it can go on at once
        self.assert_same()

    def test_a_download_that_doesnt_arrive_is_reported(self):
        self.put(self.server, "A/2001 - X/01 - One.flac", flac("one"))
        self.compare()
        os.remove(os.path.join(self.server, "A/2001 - X/01 - One.flac"))
        self.assertIn("1 file didn't work", self.update("failed").message)
        self.assertEqual({}, self.files(self.card))

    def test_extras_go_only_when_asked_and_still_not_on_the_server(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.card, "A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.card, "B/Y/1.flac", flac("extra 1"))
        self.put(self.card, "B/Y/cover.jpg", b"pic")
        self.put(self.card, "B/Y/Thumbs.db", b"junk")
        self.put(self.card, "C/2003 - Z/01 - Two.flac", flac("extra 2"))
        self.put(self.card, "wallpaper.jpg", b"mine")
        plan = self.compare()
        self.assertEqual(["B/Y/1.flac", "B/Y/cover.jpg", "C/2003 - Z/01 - Two.flac"], plan.extras)
        self.assertEqual(([], []), (plan.moves, plan.copies))
        # One of them reaches the server after the list was shown.
        self.put(self.server, "C/2003 - Z/01 - Two.flac", flac("extra 2"))
        self.run_job(self.tools.start_card_remove)
        self.assertEqual({"A/2001 - X/01 - One.flac", "C/2003 - Z/01 - Two.flac", "wallpaper.jpg"},
                         set(self.files(self.card)))
        self.assertNotIn("B", os.listdir(self.card))

    def test_a_song_in_the_way_of_a_move_is_kept(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.card, "A/2001 - X/01 - One.flac", flac("something else"))
        self.put(self.card, "old/one.flac", flac("one"))
        self.assertEqual(["A/2001 - X/01 - One.flac"], self.compare().extras)
        self.update()
        self.assertEqual({"A/2001 - X/01 - One.flac": flac("one"),
                          "A/2001 - X/01 - One (other 1).flac": flac("something else")}, self.files(self.card))
        self.assertEqual(["A/2001 - X/01 - One (other 1).flac"], self.tools.card["plan"].extras)
        self.run_job(self.tools.start_card_remove)
        self.assert_same()

    def test_the_cards_copy_of_a_song_with_a_refused_name_is_no_extra(self):
        self.put(self.server, "A/2001 - X/01 - Why?.flac", flac("why"))
        self.put(self.card, "A/2001 - X/01 - Why_.flac", flac("why"))
        self.put(self.card, "B/other.flac", flac("something else"))
        self.assertEqual(["B/other.flac"], self.compare().extras)

    def test_files_that_are_newer_on_the_server_are_told(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.server, "A/2001 - X/02 - Two.flac", flac("two", "aa"), self.NEW)
        self.put(self.pc, "A/2001 - X/02 - Two.flac", flac("two", "bb"))
        self.compare()
        self.assertEqual(1, self.tools.card["view"]["newer"])

    def test_another_card_changes_nothing(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.card, "x.flac", flac("extra"))
        self.compare()
        self.put(self.card, "y.flac", flac("also"))
        for start in (self.tools.start_card_remove, self.tools.start_card_update):
            self.compare()
            self.put(self.card, "z.flac", os.urandom(50 + len(self.files(self.card))))
            self.assertIn("Compare again", self.run_job(start, state="failed").message)
            self.assertIn("x.flac", self.files(self.card))

    def test_a_bad_server_list_stops_everything(self):
        self.put(self.card, "x.flac", flac("one"))
        job = self.run_job(self.tools.start_card_compare, state="failed")  # an empty folder: the drive is off
        self.assertIn("no music in the server's folder", job.message)
        self.tools.settings["remote"] = "/not/there"
        self.assertIn("couldn't list all", self.run_job(self.tools.start_card_compare, state="failed").message)
        self.assertIsNone(self.tools.card)
        for lines in ([], ["MUSIC-LIST-START", "H4sI"], ["MUSIC-LIST-START", "H4sI", "MUSIC-LIST-END"]):
            with self.assertRaises(music_fix.FixError):
                sd_card.read_listing(lines)

    def test_not_enough_room_moves_but_copies_nothing(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.both("A/2001 - X/02 - Two.flac", flac("two"))
        self.put(self.card, "one.flac", flac("one"))
        usage = mock.Mock(free=1000)
        with mock.patch.object(music_tools.shutil, "disk_usage", lambda p: usage):
            self.compare()
            self.assertFalse(self.tools.card["view"]["fits"])
            self.assertIn("isn't enough room", self.update("failed").message)
        self.assertEqual(["A/2001 - X/01 - One.flac"], list(self.files(self.card)))

    def test_reading_everything_finds_a_damaged_song(self):
        self.both("A/2001 - X/01 - One.flac", flac("one") + bytes(600_000) + b"end" * 30_000)
        bad = flac("one") + bytes(300_000) + b"?" + bytes(299_999) + b"end" * 30_000
        self.put(self.card, "one.flac", bad)
        self.assertEqual([], self.compare().copies)
        self.assertEqual(["A/2001 - X/01 - One.flac"], self.compare(True).changed)
        self.update()
        self.assert_same()

    def test_the_pcs_own_music_cant_be_the_card(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        for folder in (self.pc, self.dir.name, os.path.join(self.pc, "A")):
            self.tools.settings["card"] = folder
            with self.assertRaisesRegex(music_fix.FixError, "not the card"):
                self.tools.start_card_compare()

    def tick(self, on, *names, side=None):
        """What the page does: ticks files by their place in the list, or a whole list."""
        listed = self.tools.card_list()
        places = [i for i, f in enumerate(listed["files"]) if f"{f['folder']}/{f['name']}" in names]
        self.assertEqual(len(names), len(places))
        self.tools.choose_for_card(listed["id"], on, side, places)

    ODD = {"A/2001 - X/01 - Why?.flac": "A/2001 - X/01 - Why.flac",
           "A/2001 - X/02 - b.flac": "A/2001 - X/02 - b (2).flac",
           "A/2002 - What: now?/01 - It's | <so> \"odd\" *.flac": "A/2002 - What - now/01 - It's so 'odd'.flac",
           "A/2003 - Etc./01 - back\\slash.flac": "A/2003 - Etc/01 - back-slash.flac",
           "A/2003 - Etc./02 - two\nlines.flac": "A/2003 - Etc/02 - twolines.flac",
           "A/2003 - Etc./03 - Bj\udcf6rk.flac": "A/2003 - Etc/03 - Björk.flac"}

    def test_names_a_card_cant_hold_go_on_it_with_another_name(self):
        for f in self.ODD:
            self.put(self.server, f, flac(f.encode("utf-8", "surrogateescape").hex()))
        self.put(self.server, "A/2001 - X/02 - B.flac", flac("two"))
        plan = self.compare()
        self.assertEqual(self.ODD, {plan.origin(f): f for f in plan.renamed})
        self.assertEqual(["A/2001 - X/02 - B.flac"], self.tools.chosen(plan))  # the others only when asked
        self.assertEqual(6, self.tools.card["view"]["renamesLeft"])
        self.update()
        self.assertEqual(["A/2001 - X/02 - B.flac"], list(self.files(self.card)))
        self.tick(True, side="renamed")
        before = self.files(self.server)
        self.update()
        self.assertEqual(before, self.files(self.server))  # nothing is renamed there
        self.assertEqual({self.ODD.get(f, f): data for f, data in before.items()}, self.files(self.card))
        plan = self.compare()
        self.assertTrue(plan.matches)
        self.assertEqual([], plan.copies + plan.extras)
        self.assertEqual([], [n for n in os.listdir("/tmp") if n.startswith("music-tools-") and os.path.isdir("/tmp/" + n)])

    def test_why_a_name_isnt_possible(self):
        def why(f, *others):
            return next(w for source, w in sd_card.card_names([*others, f]).values() if source == f)
        self.assertEqual([], why("A/2001 - X (Live)/01 - One.flac"))
        self.assertEqual(["The file's name has : and ? in it. Memory cards don't allow those characters in names."],
                         why("A/X/01 - Who: me?.flac"))
        self.assertEqual(["The folder “Etc.” ends with a dot. Windows can't use names that do.",
                          "The file's name has ? in it. Memory cards don't allow that character in names."],
                         why("A/Etc./01 - Why?.flac"))
        self.assertIn("Only capitals differ from “A/X/B.flac”", why("A/X/b.flac", "A/X/B.flac")[0])
        self.assertIn("accents", why(unicodedata.normalize("NFD", "A/X/é.flac"), "A/X/é.flac")[0])
        self.assertIn("“Bj\ufffdrk” has letters", why("Bj\udcf6rk/X/1.flac")[0])
        self.assertIn("invisible", why("A/X/1\t.flac")[0])

    def test_names_on_the_card_never_clash(self):
        names = sd_card.card_names(["a/1.flac", "A/2.flac", "A/x?.flac", "A/x.flac", "A/x*.flac", "?/1.flac", "?.x/1.flac"])
        self.assertEqual(7, len({sd_card.key(n) for n in names}))
        self.assertEqual("A/x.flac", names["a/x.flac"][0])  # a name that's fine isn't taken by another
        self.assertEqual(1, len({n.split("/")[0] for n, (f, _) in names.items() if f[0] in "aA"}))  # one folder
        self.assertFalse(any(sd_card.name_problems(n) or n.startswith(".") for n in names))

    def test_only_whats_ticked_is_copied_and_thats_remembered(self):
        for n in (1, 2):
            self.both(f"A/2001 - X/0{n} - T.flac", flac(f"a{n}"))
        self.both("B/2002 - Y/01 - T.flac", flac("b"))
        self.compare()
        self.tick(False, "A/2001 - X/01 - T.flac", "B/2002 - Y/01 - T.flac")
        self.assertEqual((1, 2), (self.tools.card["view"]["copies"], self.tools.card["view"]["left"]))
        self.assertIn("Everything you chose", self.update().message)
        self.assertEqual(["A/2001 - X/02 - T.flac"], list(self.files(self.card)))
        # The next time Music Tools runs, with new music on the server.
        self.tools.choice = music_tools.CardChoice()
        self.both("C/2003 - Z/01 - T.flac", flac("c"))
        plan = self.compare()
        self.assertEqual(["C/2003 - Z/01 - T.flac"], self.tools.chosen(plan))
        # None, then one: new music isn't ticked by itself any more.
        self.tick(False, side="server")
        self.tick(True, "B/2002 - Y/01 - T.flac")
        self.both("D/2004 - W/01 - T.flac", flac("d"))
        self.assertEqual(["B/2002 - Y/01 - T.flac"], self.tools.chosen(self.compare()))
        self.tick(True, side="server")
        self.update()
        self.assert_same()

    def test_leaving_something_out_never_removes_it_from_the_card(self):
        self.both("A/2001 - X/01 - One.flac", flac("one", "new"), self.NEW)
        self.put(self.card, "A/2001 - X/01 - One.flac", flac("one", "old"))
        self.compare()
        self.tick(False, side="server")
        self.assertEqual((0, 0), tuple(self.tools.card["view"][k] for k in ("copies", "extras")))

    def test_music_thats_only_on_this_pc(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.put(self.pc, "P/2005 - Q/01 - Mine.flac", flac("mine"))
        self.put(self.pc, "P/2005 - Q/02 - Also mine.flac", flac("also"))
        plan = self.compare()
        self.assertEqual(["A/2001 - X/01 - One.flac"], self.tools.chosen(plan))
        self.tick(True, "P/2005 - Q/01 - Mine.flac")
        self.update()
        self.assertEqual({"A/2001 - X/01 - One.flac", "P/2005 - Q/01 - Mine.flac"}, set(self.files(self.card)))
        # It isn't on the server, but that's no reason to offer to delete it.
        plan = self.compare()
        self.assertEqual([], plan.extras)
        self.assertTrue(plan.matches)
        os.remove(os.path.join(self.pc, "P", "2005 - Q", "01 - Mine.flac"))
        self.assertEqual(["P/2005 - Q/01 - Mine.flac"], self.compare().extras)

    def test_an_album_renamed_on_the_server_is_moved_though_this_pc_has_the_old_name(self):
        self.put(self.server, "A/New/01 - S.mp3", b"song" * 50)
        for root in (self.pc, self.card):
            self.put(root, "A/Old/01 - S.mp3", b"song" * 50)
        plan = self.compare()
        self.assertEqual([("A/Old/01 - S.mp3", "A/New/01 - S.mp3")], plan.moves)
        self.assertEqual([], self.tools.chosen(plan))

    def test_the_cover_of_this_pcs_own_music_stays_with_it(self):
        self.put(self.server, "A/New/01 - S.mp3", b"song" * 50)
        self.put(self.server, "A/New/cover.jpg", b"pic 1")
        for root in (self.pc, self.card):
            self.put(root, "P/Mine/01 - M.mp3", b"mine" * 60)
            self.put(root, "P/Mine/cover.jpg", b"pic 2")
        plan = self.compare()
        self.assertEqual(([], 2), (plan.moves, len(plan.new)))

    def test_two_songs_that_differ_in_capitals_both_get_their_own_sound(self):
        self.both("B/X/B.flac", flac("one", "aa"))
        self.put(self.server, "B/X/b.flac", flac("one", "bb"))
        self.compare()
        self.tick(True, side="renamed")
        self.update()
        self.assertEqual({"B/X/B.flac": flac("one", "aa"), "B/X/b (2).flac": flac("one", "bb")}, self.files(self.card))

    def test_a_pc_song_with_the_name_another_one_gets_on_the_card(self):
        self.put(self.server, "B/X/Why?.flac", flac("server's"))
        self.put(self.pc, "B/X/Why.flac", flac("another one, longer"))
        plan = self.compare()
        self.assertEqual({"B/X/Why.flac": "B/X/Why?.flac", "B/X/Why (2).flac": "B/X/Why.flac"},
                         {f: plan.origin(f) for f in plan.renamed})
        self.assertIn("“B/X/Why?.flac” gets this name", plan.renamed["B/X/Why (2).flac"][0])

    def test_a_new_file_doesnt_take_the_name_of_one_on_the_card(self):
        self.put(self.server, "A/X/x.flac", flac("x"))
        self.put(self.server, "A/X/x?.flac", flac("question"))
        self.compare()
        self.tick(True, "A/X/x?.flac")
        self.update()
        self.put(self.server, "A/X/x*.flac", flac("a star, longer"))
        self.tools.choice = music_tools.CardChoice()  # opened again
        plan = self.compare()
        self.assertEqual(([], []), (plan.changed, self.tools.chosen(plan)))
        self.assertEqual("A/X/x*.flac", plan.origin("A/X/x (3).flac"))
        self.assertEqual(flac("question"), self.files(self.card)["A/X/x (2).flac"])

    def test_a_server_folder_that_starts_at_the_logins_home(self):
        self.put(self.server, "A/2001 - X/01 - One.flac", flac("one"))
        self.tools.settings["remote"] = os.path.basename(self.server)
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(self.dir.name)
        self.compare()
        self.update()
        self.assert_same()

    def test_the_room_needed_is_for_whats_ticked(self):
        self.both("A/2001 - X/01 - One.flac", flac("one") + bytes(900_000))
        self.both("B/2002 - Y/01 - Two.flac", flac("two"))
        usage = mock.Mock(free=600_000)
        with mock.patch.object(music_tools.shutil, "disk_usage", lambda p: usage):
            self.compare()
            self.assertFalse(self.tools.card["view"]["fits"])
            self.tick(False, "A/2001 - X/01 - One.flac")
            self.assertTrue(self.tools.card["view"]["fits"])
            self.update()
        self.assertEqual(["B/2002 - Y/01 - Two.flac"], list(self.files(self.card)))

    def test_ticks_for_an_older_list_are_refused(self):
        self.both("A/2001 - X/01 - One.flac", flac("one"))
        self.compare()
        old = self.tools.card["id"]
        self.compare()
        for look, files in ((old, [0]), (self.tools.card["id"], [5]), (self.tools.card["id"], ["x"])):
            with self.assertRaises(music_fix.FixError):
                self.tools.choose_for_card(look, False, None, files)
        self.assertEqual(1, self.tools.card["view"]["copies"])

    def test_stopping_halfway_and_going_on(self):
        for n in range(1, 6):
            self.both(f"A/2001 - X/0{n} - T{n}.flac", flac(f"s{n}"))
        self.compare()
        real = sd_card.put_in_place

        def one_then_stop(*args):
            real(*args)
            self.tools.job.stop()
        with mock.patch.object(sd_card, "put_in_place", one_then_stop):
            self.assertIn("1 copied", self.update("stopped").message)
        self.assertEqual(1, len(self.files(self.card)))
        self.assertEqual(4, len(self.tools.card["plan"].new))
        self.update()
        self.assert_same()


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
