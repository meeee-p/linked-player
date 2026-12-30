"""
Music Tools: one window for getting music from this PC onto the server.

  Check & fix   the music check (names, covers, tags) with its Rename / Fix buttons
  Upload        adds volume leveling tags (rsgain), shows what would change, then uploads (WinSCP)
  SD card       puts the music you choose, from the server and this PC, on a music player's card
  Server check  runs the same check on the server, over SSH
  Settings      the folders, the WinSCP site and SSH login, and whether the tools are installed

It's a small web server on 127.0.0.1 shown in an Edge app window (no tabs or address bar), so it
needs nothing beyond Python. Only this PC can reach it, and every request needs the key that's in
the page. It stops by itself a little after its window is closed (unless an upload is still going:
then it stops when that's done). Opening it again while it runs brings up the same one.

Start it with "Music Tools.bat" (tools/windows) or the desktop shortcut it can make. Settings are
kept in %APPDATA%\\Linked Player\\Music Tools\\settings.json; the first time they're read from the
.bat files next to it, so values set there carry over.
"""
import configparser
import http.server
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import traceback
import urllib.parse
import urllib.request
import webbrowser
from collections import deque

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import check_music_names as cm  # noqa: E402
import music_fix  # noqa: E402
import sd_card  # noqa: E402

WINDOWS = os.name == "nt"
NO_WINDOW = 0x08000000 if WINDOWS else 0  # CREATE_NO_WINDOW: no console flashing up
DATA_DIR = (os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "Linked Player", "Music Tools")
            if WINDOWS else os.path.join(os.path.expanduser("~"), ".config", "linked-player", "music-tools"))
SETTINGS_FILE = os.path.join(DATA_DIR, "settings.json")
INSTANCE_FILE = os.path.join(DATA_DIR, "running.json")
CARD_CHOICE = os.path.join(DATA_DIR, "sd-card-choice.json")  # what was ticked for the card
CARD_LOG = os.path.join(DATA_DIR, "sd-card.txt")  # what was moved, copied and removed on the card
ERROR_LOG = os.path.join(DATA_DIR, "errors.txt")
FILEMASK = "|desktop.ini; Thumbs.db; *.tmp; .*"
QUIET_EXIT_S = 180  # no sign of the window for this long: stop (hidden windows check in rarely)

DEFAULTS = {
    "local": "",            # the Lossless folder on this PC
    "site": "Music server",  # the WinSCP site
    "remote": "",           # the Lossless folder on the server
    "ssh": "",              # user@server, for the server check
    "card": "",             # the music folder on the SD card (often the card itself)
    "replaygain": True,     # add volume leveling tags before uploading
    "winscp": "",           # WinSCP.com, if not in the usual places
    "key": "",              # the .ppk key file, if the WinSCP site doesn't say which one it uses
    "rsgain": "",           # rsgain.exe, if not next to this or on PATH
    "log": os.path.join(os.path.expanduser("~"), "Documents", "Music check changes.txt"),
}


# ---------- settings ----------

def bat_values():
    """`set NAME=value` lines from the .bat files next to this (the old way of setting things)."""
    found = {}
    for folder in (HERE, os.path.join(HERE, "windows")):
        for name in ("Upload music.bat", "Check music on this PC.bat", "Check music.bat"):
            try:
                with open(os.path.join(folder, name), encoding="utf-8", errors="replace") as f:
                    for line in f:
                        m = re.match(r"\s*set\s+([A-Z]+)=(.*?)\s*$", line, re.I)
                        if m and m.group(1).upper() not in found:
                            found[m.group(1).upper()] = m.group(2)
            except OSError:
                pass
    out = {}
    placeholder = re.compile(r"YOU\b|your-server", re.I)
    if found.get("LOCAL") and not placeholder.search(found["LOCAL"]):
        out["local"] = found["LOCAL"]
    if found.get("SITE"):
        out["site"] = found["SITE"]
    if found.get("REMOTE") and not placeholder.search(found["REMOTE"]):
        out["remote"] = found["REMOTE"]
    if found.get("SERVER") and not placeholder.search(found["SERVER"]):
        out["ssh"] = found["SERVER"]
    if found.get("REPLAYGAIN"):
        out["replaygain"] = found["REPLAYGAIN"].lower() == "yes"
    return out


def load_settings():
    s = dict(DEFAULTS)
    try:
        with open(SETTINGS_FILE, encoding="utf-8") as f:
            s.update({k: v for k, v in json.load(f).items() if k in DEFAULTS})
    except (OSError, ValueError):
        s.update(bat_values())
    return s


def save_settings(s):
    os.makedirs(DATA_DIR, exist_ok=True)
    tmp = SETTINGS_FILE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(s, f, indent=2, ensure_ascii=False)
    os.replace(tmp, SETTINGS_FILE)


# ---------- finding the programs ----------

def first_file(paths):
    return next((p for p in paths if p and os.path.isfile(p)), "")


def find_winscp(s):
    env = os.environ.get
    return first_file([
        s.get("winscp"),
        os.path.join(env("ProgramFiles(x86)", ""), "WinSCP", "WinSCP.com"),
        os.path.join(env("ProgramFiles", ""), "WinSCP", "WinSCP.com"),
        os.path.join(env("LOCALAPPDATA", ""), "Programs", "WinSCP", "WinSCP.com"),
        shutil.which("winscp.com") or "",
    ])


def find_rsgain(s):
    env = os.environ.get
    exe = "rsgain.exe" if WINDOWS else "rsgain"
    return first_file([
        s.get("rsgain"),
        os.path.join(HERE, exe), os.path.join(HERE, "windows", exe),
        shutil.which("rsgain") or "",
        os.path.join(env("ProgramFiles", ""), "rsgain", exe),
        os.path.join(env("LOCALAPPDATA", ""), "Programs", "rsgain", exe),
    ])


def find_pageant(s):
    """Pageant keeps an unlocked key in memory, where WinSCP finds it. It comes with WinSCP."""
    env = os.environ.get
    winscp = find_winscp(s)
    return first_file([
        winscp and os.path.join(os.path.dirname(winscp), "PuTTY", "pageant.exe"),
        os.path.join(env("ProgramFiles", ""), "PuTTY", "pageant.exe"),
        os.path.join(env("ProgramFiles(x86)", ""), "PuTTY", "pageant.exe"),
        shutil.which("pageant") or "",
    ])


def find_ssh():
    return shutil.which("ssh") or ""


def has_mutagen():
    try:
        import mutagen  # noqa: F401
        return True
    except ImportError:
        return False


def find_edge():
    env = os.environ.get
    return first_file([
        os.path.join(env("ProgramFiles(x86)", ""), "Microsoft", "Edge", "Application", "msedge.exe"),
        os.path.join(env("ProgramFiles", ""), "Microsoft", "Edge", "Application", "msedge.exe"),
    ])


# ---------- the site's key ----------

def saved_sites(winscp):
    """WinSCP's saved sites: (name, key file) as WinSCP wrote them, from its .ini file or the registry."""
    for path in (os.path.join(os.path.dirname(winscp), "WinSCP.ini"),
                 os.path.join(os.environ.get("APPDATA", ""), "WinSCP.ini")):
        ini = configparser.RawConfigParser(strict=False, delimiters=("=",))
        try:
            with open(path, encoding="utf-8-sig", errors="replace") as f:
                ini.read_file(f)
        except (OSError, configparser.Error):
            continue
        for section in ini.sections():
            if section.startswith("Sessions\\"):
                yield section[len("Sessions\\"):], ini.get(section, "PublicKeyFile", fallback="")
    if not WINDOWS:
        return
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Martin Prikryl\WinSCP 2\Sessions") as sites:
            for i in range(winreg.QueryInfoKey(sites)[0]):
                name = winreg.EnumKey(sites, i)
                try:
                    with winreg.OpenKey(sites, name) as site:
                        yield name, str(winreg.QueryValueEx(site, "PublicKeyFile")[0])
                except OSError:
                    pass  # a site without a key
    except OSError:
        pass


def site_key(s):
    """The key file the WinSCP site uses. Only its path: the key itself is never read here."""
    def plain(text):  # WinSCP writes spaces, backslashes and other letters as %20, %5C, …
        return urllib.parse.unquote(text).lstrip("\ufeff")
    return first_file([
        os.path.expandvars(plain(key)) for name, key in saved_sites(find_winscp(s))
        if key and plain(name).lower() == s["site"].strip().lower()])


def unlock_key(s):
    """Opens Pageant with the site's key: it asks for the passphrase itself, so this app never sees it.
    False when it isn't known which key that is."""
    pageant = find_pageant(s)
    if not pageant:
        raise music_fix.FixError("Can't find Pageant, which comes with WinSCP. Install WinSCP again from winscp.net, "
                                 "with all its parts.")
    key = site_key(s) or first_file([s.get("key")])
    if not key:
        return False
    try:
        subprocess.Popen([pageant, key])
    except OSError as e:
        raise music_fix.FixError(f"Couldn't open Pageant: {e.strerror or e}")
    return True


LOCKED = "Your server key is locked. Unlock it with its passphrase, then try again."


def is_locked(job):
    """After WinSCP failed: did it ask for the key's passphrase? Nobody can type it there, so the page
    then offers "Unlock key"."""
    locked = any(re.search(r"\bpassphrase\b.*\bkey\b|\bkey\b.*\bpassphrase\b", line, re.I) for line in job.lines)
    if locked:
        job.result = {"locked": True}
    return locked


def check_locked(job):
    if is_locked(job):
        raise music_fix.FixError(LOCKED)


# ---------- WinSCP's preview ----------

PREVIEW_KINDS = (
    ("new", re.compile(r"^New local file (.+)$")),
    ("newdir", re.compile(r"^New local directory (.+)$")),
    ("changed", re.compile(r"^Local file (.+?) (?:is )?(?:newer|older|different|larger|smaller)\b.*$")),
    ("changed", re.compile(r"^Local file (.+)$")),
    ("removed", re.compile(r"^Orphan remote (?:file|directory) (.+)$")),
)


def strip_details(path):
    """'D:\\x\\a.flac [2024-01-02T10:00:00.000Z, 1234]' -> 'D:\\x\\a.flac'."""
    path = re.sub(r"\s+\[[^\]]*\]\s*$", "", path.strip())
    path = re.sub(r"\s+\(\d[\d,. ]*(?:B|KB|MB|GB|bytes)?\)\s*$", "", path)
    return path.strip()


def relative_to(path, base, sep):
    if base and path.lower().startswith(base.rstrip("\\/").lower() + sep):
        return path[len(base.rstrip("\\/")) + 1:]
    return path


def parse_preview(lines, local, remote):
    """WinSCP's `synchronize -preview` lines -> {'new': [...], 'changed': [...], 'removed': [...],
    'folders': n, 'nothing': bool, 'other': [...]} with paths relative to the two folders."""
    out = {"new": [], "changed": [], "removed": [], "folders": 0, "nothing": False, "other": []}
    for raw in lines:
        line = raw.rstrip()
        if not line.strip():
            continue
        if re.search(r"nothing to synchroni[sz]e", line, re.I):
            out["nothing"] = True
            continue
        if line[:1].isspace():
            continue  # a detail line under the one before (times, sizes)
        for kind, rx in PREVIEW_KINDS:
            m = rx.match(line)
            if not m:
                continue
            path = strip_details(m.group(1))
            if kind == "newdir":
                out["folders"] += 1
            elif kind == "removed":
                out["removed"].append(relative_to(path, remote, "/"))
            else:
                out[kind].append(relative_to(path, local, "\\" if "\\" in path else "/"))
            break
        else:
            if not re.match(r"^(Searching|Connecting|Authenticat|Using|Starting the session|Session started|Active session|"
                            r"Comparing|Local '|Differences found|Synchroniz|Winscp|batch|confirm|Host key)",
                            line, re.I):
                out["other"].append(line)
    return out


def by_album(paths):
    """['Artist\\2001 - Album\\01 - x.flac', …] -> [{'album': 'Artist / 2001 - Album', 'count': n}]."""
    groups = {}
    for p in paths:
        parts = re.split(r"[\\/]", p)
        album = " / ".join(parts[:-1]) or "(top folder)"
        groups[album] = groups.get(album, 0) + 1
    return [{"album": a, "count": n} for a, n in sorted(groups.items(), key=lambda kv: kv[0].lower())]


def script_file(site, commands, on_error="abort"):
    """A WinSCP script file (quotes in its own syntax, so nothing goes through the command line)."""
    lines = [f"option batch {on_error}", "option confirm off", "open " + quoted(site), *commands, "exit"]
    fd, path = tempfile.mkstemp(prefix="music-tools-", suffix=".txt")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write("\r\n".join(lines) + "\r\n")
    return path


def quoted(text):
    return '"' + text.replace('"', '""') + '"'


def winscp_script(s, preview, delete=True):
    """The upload. Without [delete], songs that are only on the server stay there."""
    return script_file(s["site"], [
        "synchronize remote" + (" -delete" if delete else "") + " -criteria=time,size -filemask=" + quoted(FILEMASK)
        + (" -preview" if preview else "") + " " + quoted(s["local"]) + " " + quoted(s["remote"])])


def short_path(path):
    """Windows' short form of a path (no spaces), for programs given it inside a switch."""
    if not WINDOWS or " " not in path:
        return path
    import ctypes
    buf = ctypes.create_unicode_buffer(1024)
    n = ctypes.windll.kernel32.GetShortPathNameW(path, buf, 1024)
    return buf.value if 0 < n < 1024 else path


# ---------- jobs (one at a time) ----------

ANSI = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")


def decode(data):
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        return data.decode("oem" if WINDOWS else "latin-1", errors="replace")


class Job:
    def __init__(self, kind, title):
        self.kind, self.title = kind, title
        self.lines = deque(maxlen=3000)
        self.seq = 0  # number of lines ever added
        self.state = "running"  # running / done / failed / stopped
        self.message = ""
        self.progress = None  # [done, of], and a unit if it isn't files
        self.result = None
        self.proc = None
        self.stop_asked = False
        self.started = time.time()
        self.lock = threading.Lock()

    def add(self, text):
        with self.lock:
            for part in re.split(r"[\r\n]+", ANSI.sub("", text)):
                if part.strip():
                    self.lines.append(part.rstrip())
                    self.seq += 1

    def view(self, since):
        with self.lock:
            first = self.seq - len(self.lines)
            start = max(since, first)
            return {"kind": self.kind, "title": self.title, "state": self.state, "message": self.message,
                    "progress": self.progress, "result": self.result, "seq": self.seq,
                    "lines": list(self.lines)[start - first:], "seconds": int(time.time() - self.started)}

    def run(self, args, on_line=None, show=lambda text: True):
        """Runs a program, its output into the log (the lines [show] says yes to). Returns its exit
        code (None if it couldn't start)."""
        self.add("> " + " ".join(os.path.basename(a) if i == 0 else a for i, a in enumerate(args)))
        try:
            self.proc = subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                         stderr=subprocess.STDOUT, creationflags=NO_WINDOW)
        except OSError as e:
            self.add(f"Couldn't start {os.path.basename(args[0])}: {e}")
            return None
        buf = b""
        while True:
            chunk = self.proc.stdout.read1(4096) if hasattr(self.proc.stdout, "read1") else self.proc.stdout.read(4096)
            if not chunk:
                break
            buf += chunk
            *done, buf = re.split(rb"\r\n|\n|\r", buf)
            for line in done:
                text = decode(line)
                if show(text):
                    self.add(text)
                if on_line:
                    on_line(ANSI.sub("", text))
        if buf:
            self.add(decode(buf))
            if on_line:
                on_line(ANSI.sub("", decode(buf)))
        self.proc.stdout.close()
        return self.proc.wait()

    def stop(self):
        self.stop_asked = True
        if self.proc and self.proc.poll() is None:
            try:
                self.proc.terminate()
            except OSError:
                pass


class CardChoice:
    """What goes on the card: for each list on the page whether everything in it does, and which files
    are the other way round (by their own path, not the card's). New music follows the list, so a choice
    still holds after the next upload. [names]: what files with a name a card refuses are called there."""
    START = {"server": True, "pc": False, "renamed": False}

    def __init__(self):
        self.sides = {side: [on, set()] for side, on in self.START.items()}
        self.names = {}
        try:
            with open(CARD_CHOICE, encoding="utf-8") as f:
                data = json.load(f)
            for side in self.sides:
                self.sides[side] = [bool(data[side]["all"]), set(map(str, data[side]["except"]))]
            self.names = {str(path): str(name) for path, name in data["names"].items()}
        except (OSError, ValueError, TypeError, KeyError, AttributeError):
            pass  # nothing chosen yet

    def has(self, side, f):
        everything, but = self.sides[side]
        return everything != (f in but)

    def set_all(self, side, on):
        self.sides[side] = [on, set()]

    def set(self, side, files, on):
        everything, but = self.sides[side]
        (but.difference_update if on == everything else but.update)(files)

    def save(self):
        os.makedirs(DATA_DIR, exist_ok=True)
        with open(CARD_CHOICE + ".tmp", "w", encoding="utf-8") as f:
            json.dump({**{side: {"all": on, "except": sorted(but)} for side, (on, but) in self.sides.items()},
                       "names": self.names}, f, indent=1)
        os.replace(CARD_CHOICE + ".tmp", CARD_CHOICE)


class Tools:
    def __init__(self):
        self.settings = load_settings()
        self.job = None
        self.library = None  # music_fix.Library after a check
        self.library_lock = threading.Lock()
        self.check_gen = 0  # goes up with each finished check, so the page reloads the report
        self.check_summary = ""
        self.preview = None  # the last upload preview, with the settings it was made with
        self.card = None  # the last look at the SD card (sd_card.Plan and what it was made from)
        self.card_looks = 0  # goes up with each look at the card, so the page asks for the list again
        self.choice = CardChoice()
        self.choice_lock = threading.Lock()
        self.last_seen = time.time()
        self.bye_at = None

    # ---- state for the page ----

    def status(self):
        s = self.settings
        winscp, rsgain = find_winscp(s), find_rsgain(s)
        return {
            "settings": s,
            "tools": {
                "python": sys.version.split()[0],
                "mutagen": has_mutagen(),
                "winscp": winscp,
                "rsgain": rsgain,
                "ssh": find_ssh(),
                "siteKey": bool(site_key(s)),
            },
            "localOk": bool(s["local"]) and os.path.isdir(s["local"]),
            "checked": self.library is not None,
            "checkGen": self.check_gen,
            "checkSummary": self.check_summary,
            "preview": self.preview,
            "card": self.card and self.card["view"],
            "windows": WINDOWS,
            "dataDir": DATA_DIR,
        }

    def busy(self):
        return self.job is not None and self.job.state == "running"

    def start(self, kind, title, work):
        if self.busy():
            raise music_fix.FixError(f"Wait for “{self.job.title}” to finish first.")
        job = Job(kind, title)
        self.job = job

        def body():
            try:
                work(job)
                if job.state == "running":
                    job.state = "stopped" if job.stop_asked else "done"
            except music_fix.FixError as e:
                job.state, job.message = "failed", str(e)
            except Exception as e:  # noqa: BLE001 - shown in the page
                job.state, job.message = "failed", f"Something went wrong: {e}"
                job.add(traceback.format_exc())
            if job.stop_asked and job.state != "failed":
                job.state, job.message = "stopped", job.message or "Stopped."
        threading.Thread(target=body, daemon=True).start()
        return job

    def need(self, *keys):
        s = self.settings
        names = {"local": "the music folder on this PC", "site": "the WinSCP site",
                 "remote": "the music folder on the server", "ssh": "the server login (user@server)",
                 "card": "the music folder on the card"}
        missing = [names[k] for k in keys if not str(s.get(k) or "").strip()]
        if missing:
            raise music_fix.FixError("Set " + " and ".join(missing) + " in Settings first.")
        if "local" in keys and not os.path.isdir(s["local"]):
            raise music_fix.FixError(f"Can't find the folder {s['local']}. Check it in Settings.")

    # ---- the jobs ----

    def start_check(self):
        self.need("local")
        s = dict(self.settings)

        def work(job):
            job.add(f"Checking {s['local']}")

            def progress(done, of):
                job.progress = [done, of]
            lib = music_fix.Library(s["local"], log_path=s["log"], progress=progress)
            with self.library_lock:
                self.library = lib
            n = len(lib.entries)
            job.result = {"files": lib.files, "folders": n}
            job.message = (f"Checked {cm.plural(lib.files, 'music file')}: "
                           + ("everything looks right." if n == 0 else f"{cm.plural(n, 'folder')} to fix."))
            self.check_summary = job.message + " (" + time.strftime("%H:%M") + ")"
            self.check_gen += 1
        return self.start("check", "Checking your music", work)

    def add_tags(self, job, s):
        rsgain = find_rsgain(s)
        if not rsgain:
            raise music_fix.FixError("rsgain isn't installed, so volume leveling tags can't be added. "
                                     "Get it (see Settings), or switch the tags off for this upload.")
        job.add("Adding volume leveling tags to songs that don't have them yet…")
        albums = [0]

        def line(text):
            if re.search(r"^\s*(Album|Scanning|Directory)\b|\bscanning directory\b", text, re.I):
                albums[0] += 1
                job.progress = [albums[0], 0]
        code = job.run([rsgain, "easy", "-S", "-m", "4", s["local"]], line)
        if job.stop_asked:
            return False
        if code != 0:
            raise music_fix.FixError("rsgain stopped with a problem (see Details). Nothing was uploaded.")
        job.add("Volume leveling tags: done.")
        return True

    def start_preview(self, with_tags):
        self.need("local", "site", "remote")
        s = dict(self.settings)
        winscp = find_winscp(s)
        if not winscp:
            raise music_fix.FixError("WinSCP isn't installed. Get it from winscp.net, then try again.")
        self.preview = None

        def work(job):
            if with_tags and not self.add_tags(job, s):
                return
            job.progress = None
            found = self.compare(job, s, winscp)
            if found is None:
                return
            job.result = self.preview = result = self.preview_of(found, s)
            job.message = ("Everything is already on the server." if result["nothing"] else "Here's what would change.")
        return self.start("preview", "Seeing what would change", work)

    @staticmethod
    def compare(job, s, winscp):
        """What an upload would change right now (`parse_preview`), or None when it was stopped."""
        job.add("Comparing this PC with the server…")
        lines = []
        script = winscp_script(s, preview=True)
        try:
            code = job.run([winscp, "/script=" + short_path(script), "/nointeractiveinput"], lines.append)
        finally:
            os.remove(script)
        if job.stop_asked:
            return None
        if code != 0:
            check_locked(job)
            raise music_fix.FixError("WinSCP couldn't connect or compare (see Details). Check the site "
                                     "name and the two folders in Settings, and that the site has its "
                                     "password or key saved in WinSCP.")
        return parse_preview(lines, s["local"], s["remote"])

    @staticmethod
    def preview_of(found, s):
        """What the page shows of [found]. "gone": every file that would be deleted from the server."""
        some = bool(found["new"] or found["changed"] or found["removed"])
        unread = bool(found["other"]) and not some
        return {
            "new": len(found["new"]), "changed": len(found["changed"]), "removed": len(found["removed"]),
            "newAlbums": by_album(found["new"]), "changedAlbums": by_album(found["changed"]),
            "removedAlbums": by_album(found["removed"]), "gone": found["removed"],
            "nothing": not unread and (found["nothing"] or not some),
            "unread": unread, "lines": found["other"],
            "key": [s["local"], s["site"], s["remote"]],
            "when": time.strftime("%H:%M"),
        }

    def start_upload(self):
        self.need("local", "site", "remote")
        s = dict(self.settings)
        p = self.preview
        if not p or p["key"] != [s["local"], s["site"], s["remote"]]:
            raise music_fix.FixError("See what would change first.")
        winscp = find_winscp(s)
        if not winscp:
            raise music_fix.FixError("WinSCP isn't installed.")

        def work(job):
            # Compared again first: only songs you were shown are ever deleted from the server. (The
            # list on the page may be old, or a drive with music may not be there right now.)
            found = self.compare(job, s, winscp)
            if found is None:
                return
            now = self.preview_of(found, s)
            unseen = set(now["gone"]) - set(p["gone"])
            strange = set(now["lines"]) - set(p["lines"]) if now["gone"] else set()
            if unseen or strange:
                self.preview = now
                if not unseen:
                    raise music_fix.FixError("Nothing was uploaded: WinSCP's list now has lines this app can't read, and "
                                             "they could be files it would delete. Check them below, then upload again.")
                raise music_fix.FixError(f"Nothing was uploaded: {cm.plural(len(unseen), 'more file')} would now be "
                                         "deleted from the server than the list showed. Check the new list, then "
                                         "upload again.")
            total = now["new"] + now["changed"]
            sent = [0]
            job.progress = [0, total]

            def line(text):
                if re.search(r"\|\s*100\s*%\s*$", text):
                    sent[0] += 1
                    job.progress = [min(sent[0], total), total]
            script = winscp_script(s, preview=False, delete=bool(now["gone"]))
            try:
                code = job.run([winscp, "/script=" + short_path(script), "/nointeractiveinput"], line)
            finally:
                os.remove(script)
            if job.stop_asked:
                job.message = "Stopped. Run it again to finish: files already sent aren't sent twice."
                return
            if code != 0:
                check_locked(job)
                raise music_fix.FixError("Something went wrong while uploading (see Details). Run it again "
                                         "to finish: files already sent aren't sent twice.")
            self.preview = None
            job.progress = [total, total]
            job.result = {"sent": total, "removed": now["removed"]}
            job.message = "Done. The server checks the new music's names in about a minute."
            if found["other"] and not now["gone"]:
                job.message += (" Nothing was deleted from the server, because WinSCP's list had lines this app "
                                "couldn't read (see Details).")
        return self.start("upload", "Uploading", work)

    def start_server_check(self):
        self.need("ssh")
        s = dict(self.settings)
        ssh = find_ssh()
        if not ssh:
            raise music_fix.FixError("This PC doesn't have ssh. In Windows: Settings → System → Optional "
                                     "features → OpenSSH Client.")

        def work(job):
            code = job.run([ssh, "-o", "BatchMode=yes", "-o", "ConnectTimeout=15", s["ssh"],
                            "~/linked-player-tools/check-music"])
            text = "\n".join(job.lines)
            if code == 255 and re.search(r"Permission denied|password", text, re.I):
                job.result = {"needsWindow": True}
                raise music_fix.FixError("The server asks for a password, which this window can't type. "
                                         "Use “Open in a terminal” below, or set up an SSH key.")
            if code == 255:
                raise music_fix.FixError("Couldn't reach the server (see Details). Is it on, and is the "
                                         "login in Settings right?")
            # The check says "Checked N …" when it got to the end; without that it didn't finish.
            if code != 0 and not re.search(r"^Checked \d+ ", text, re.M):
                raise music_fix.FixError("The check on the server didn't finish (see Details), so this says "
                                         "nothing about your music. Is ~/linked-player-tools up to date there?")
            job.result = {"code": code}
            job.message = ("All the music on the server follows the format." if code == 0
                           else "The server found music to fix: see below.")
        return self.start("server", "Checking the server", work)

    # ---- the SD card ----

    def card_ready(self):
        """The settings for the card's jobs, once it's sure the card's folder can be the card's."""
        s = dict(self.settings)
        if not s["card"]:
            raise music_fix.FixError("Choose your card first.")
        self.need("local", "site", "remote")
        if not os.path.isdir(s["card"]):
            raise music_fix.FixError(f"Can't find {s['card']}. Is the card in? It may have another drive letter now: "
                                     "choose it again.")
        card, local = (os.path.normcase(os.path.realpath(s[k])) for k in ("card", "local"))
        inside = [os.path.join(p, "") for p in (card, local)]
        if inside[0].startswith(inside[1]) or inside[1].startswith(inside[0]):
            raise music_fix.FixError("That's your music on this PC, not the card. Choose the card.")
        if WINDOWS and os.path.splitdrive(card)[0].lower() == os.environ.get("SystemDrive", "C:").lower():
            raise music_fix.FixError("That folder is on Windows' own drive, not on a card. Choose the card.")
        return s

    @staticmethod
    def server_list(job, s):
        """What the server has: {path: (size, time)}."""
        winscp = find_winscp(s)
        if not winscp:
            raise music_fix.FixError("WinSCP isn't installed. Get it from winscp.net, then try again.")
        job.title, job.progress = "Asking the server what it has", None
        lines, inside = [], [False]

        def show(text):  # the list itself is packed: thousands of letters nobody can read
            inside[0] = text.strip() == sd_card.START or inside[0] and text.strip() != sd_card.END
            return not inside[0] and text.strip() != sd_card.END
        script = script_file(s["site"], ["call " + sd_card.list_command(s["remote"])])
        try:
            code = job.run([winscp, "/script=" + short_path(script), "/nointeractiveinput"], lines.append, show)
        finally:
            os.remove(script)
        if job.stop_asked:
            raise sd_card.Stopped
        if code != 0 and sd_card.START not in [line.strip() for line in lines]:
            check_locked(job)
            raise music_fix.FixError("WinSCP couldn't get the server's list (see Details). Check the site name in "
                                     "Settings, and that the site has its password or key saved in WinSCP.")
        files = sd_card.read_listing(lines)
        job.add(f"The server has {cm.plural(len(files), 'file')} (songs, covers and lyrics).")
        return files

    @staticmethod
    def card_step(job, title, done=0, of=0, unit=""):
        """What the page shows now. Stop works here."""
        if job.stop_asked:
            raise sd_card.Stopped
        if title != job.title:
            job.add(title + "…")
        job.title, job.progress = title, [done, of, unit] if of else None

    def look_at_card(self, job, s, server, damaged=()):
        """Lists the card and this PC, and makes the plan and what the page shows of it."""
        def counting(title):
            return lambda n: self.card_step(job, title) if n % 100 == 0 else None
        self.card_step(job, "Reading the card")
        card = sd_card.scan(s["card"], counting("Reading the card"))
        self.card_step(job, "Reading this PC's music")
        pc = sd_card.scan(s["local"], counting("Reading this PC's music"))
        plan = sd_card.make_plan(server, card, pc, s["card"], s["local"], damaged,
                                 lambda title, i, n: self.card_step(job, title, i, n), self.choice.names)
        given = {plan.origin(f): f for f in plan.renamed}
        if given != self.choice.names:
            self.choice.names = given
            try:
                self.choice.save()
            except OSError as e:
                job.add(f"Couldn't keep the names for the card: {e.strerror or e}")
        self.card_looks += 1
        self.card = {"plan": plan, "pc": pc, "damaged": set(damaged), "key": self.card_key(s), "id": self.card_looks}
        self.show_card(s)
        return plan

    @staticmethod
    def card_key(s):
        return [s["card"], s["local"], s["site"], s["remote"]]

    def chosen(self, plan):
        """The files to copy that are ticked."""
        return [f for f in plan.copies if self.choice.has(plan.side(f), plan.origin(f))]

    def show_card(self, s):
        plan = self.card["plan"]
        copies = self.chosen(plan)
        need, free = plan.room_needed(copies), shutil.disk_usage(s["card"]).free
        left = set(plan.copies) - set(copies)
        self.card["view"] = {
            "id": self.card["id"],
            "moves": len(plan.moves), "copies": len(copies), "extras": len(plan.extras),
            "songs": sum(map(sd_card.is_song, plan.server)), "cardSongs": sum(map(sd_card.is_song, plan.card)),
            "extraSongs": sum(map(sd_card.is_song, plan.extras)),
            "movedAlbums": by_album([dst for _, dst in plan.moves]), "extraAlbums": by_album(plan.extras),
            "newer": len(plan.newer), "damaged": len(self.card["damaged"]),
            "downloads": sum(f not in plan.on_pc for f in copies),
            "bytes": sum(plan.files[f][0] for f in copies),
            "need": need, "free": free, "fits": need <= free,
            "toChoose": len(plan.copies), "left": sum(plan.side(f) == "server" for f in left),
            "renamesLeft": sum(plan.side(f) == "renamed" for f in left),
            "all": {side: on for side, (on, _) in self.choice.sides.items()},
            "matches": plan.matches, "key": self.card["key"], "when": time.strftime("%H:%M"),
        }

    def card_list(self):
        """Every file that could be copied, for the page to choose from. In the order of plan.copies."""
        shown = self.card
        if not shown:
            raise music_fix.FixError("Compare the card first.")
        plan, changed, files = shown["plan"], set(shown["plan"].changed), []
        for f in plan.copies:
            side = plan.side(f)
            folder, _, name = plan.origin(f).rpartition("/")
            one = {"side": side, "folder": folder, "name": name, "size": plan.files[f][0],
                   "on": self.choice.has(side, plan.origin(f)), "song": sd_card.is_song(f)}
            if f in changed:
                one["changed"] = True
            if side == "renamed":
                one.update(to=f, why=plan.renamed[f])
            files.append(one)
        return {"id": shown["id"], "files": files}

    def choose_for_card(self, look, on, side=None, files=()):
        """Ticks or unticks files (their places in card_list), or everything in one of its lists."""
        with self.choice_lock:
            if self.busy():
                raise music_fix.FixError(f"Wait for “{self.job.title}” to finish first.")
            shown = self.card
            if not shown or shown["id"] != look:
                raise music_fix.FixError("The list has changed. Compare the card again.")
            copies = shown["plan"].copies
            if side is not None:
                if side not in CardChoice.START:
                    raise music_fix.FixError("Unknown request.")
                self.choice.set_all(side, on)
            else:
                sides = {}
                for i in files:
                    if not isinstance(i, int) or not 0 <= i < len(copies):
                        raise music_fix.FixError("Unknown request.")
                    sides.setdefault(shown["plan"].side(copies[i]), []).append(shown["plan"].origin(copies[i]))
                for name, some in sides.items():
                    self.choice.set(name, some, on)
            try:
                self.choice.save()
                self.show_card({"card": shown["key"][0]})
            except OSError as e:
                raise music_fix.FixError(f"Couldn't keep your choice: {e.strerror or e}")

    def start_card(self, title, work):
        """A job for the card. Whatever happens, no half-copied files stay behind."""
        s = self.card_ready()

        def body(job):
            try:
                work(job, s)
            except sd_card.Stopped:
                pass
            finally:
                sd_card.clear_temp(s["card"])
        return self.start("card", title, body)

    def start_card_compare(self, every_byte=False):
        def work(job, s):
            self.card = None
            server = self.server_list(job, s)
            plan = self.look_at_card(job, s, server)
            if every_byte:
                damaged = self.read_all(job, s, plan)
                if damaged:
                    self.card = None
                    plan = self.look_at_card(job, s, server, damaged)
            job.message = "Finished comparing." if plan.matches else "Here's what's different."
        return self.start_card("Comparing the card with the server", work)

    def read_all(self, job, s, plan):
        """Reads the card's songs to the end and compares them with this PC's: finds damaged ones."""
        copies = set(plan.copies)
        at = {dst: src for src, dst in plan.moves}
        here = {sd_card.key(c): c for c in plan.card}
        check = [(at.get(f) or here[sd_card.key(f)], f) for f in plan.on_pc if f not in copies]
        total, read, damaged = sum(plan.files[f][0] for _, f in check), [0], []
        title = "Reading every song on the card"

        def on_bytes(n):
            read[0] += n
            self.card_step(job, title, read[0] >> 20, total >> 20, "MB")
        for c, f in check:
            if not sd_card.same_bytes(sd_card.full(s["local"], plan.on_pc[f]), sd_card.full(s["card"], c), on_bytes):
                if not os.path.isdir(s["card"]):
                    raise music_fix.FixError("The card is gone. Put it back in and compare again.")
                damaged.append(f)
                job.add(f"Not the same as on this PC: {c}")
        job.add(f"Read {cm.plural(len(check), 'file')}: {len(damaged)} damaged or different.")
        return damaged

    def shown_card(self, s):
        """The last comparison, if it still fits the card that's in now."""
        if not self.card or self.card["key"] != self.card_key(s):
            raise music_fix.FixError("Compare the card first.")
        if sd_card.scan(s["card"]) != self.card["plan"].card:
            self.card = None
            raise music_fix.FixError("Nothing was changed: the card isn't the same as when you compared it. Compare again.")
        return self.card

    def start_card_update(self):
        """Moves songs to their folders, then copies what's ticked (if it fits)."""
        def work(job, s):
            self.card_step(job, "Checking the card")
            shown = self.shown_card(s)
            plan, pc, damaged = shown["plan"], shown["pc"], set(shown["damaged"])
            copies, fits = self.chosen(plan), shown["view"]["fits"]
            counts, problems = {"moved": 0, "copied": 0}, []

            def failed(f, e):
                problems.append(f)
                card_log("E", f"{f}: {e}")
                job.add(f"Couldn't do {f}: {getattr(e, 'strerror', None) or e}")

            def moved(src, dst):
                counts["moved"] += 1
                card_log("I", f"moved {src} -> {dst}")
                job.progress = [counts["moved"], len(plan.moves)]

            def copied(f):
                counts["copied"] += 1
                damaged.discard(f)
                card_log("I", f"copied {f}" + (f" (from {plan.origin(f)})" if f in plan.renamed else ""))
            try:
                if plan.moves:
                    self.card_step(job, "Moving songs to the right folders", 0, len(plan.moves))
                    sd_card.move_files(s["card"], plan, moved, failed, lambda: job.stop_asked)
                if copies and fits and not job.stop_asked:
                    self.copy_to_card(job, s, plan, pc, copies, copied, failed)
            except sd_card.Stopped:
                pass
            except music_fix.FixError as e:
                self.card = None
                card_log("E", str(e))
                raise
            stopped, job.stop_asked = job.stop_asked, False
            sd_card.clear_temp(s["card"])
            self.card = None
            self.look_at_card(job, s, plan.server, damaged)
            did = f"{counts['moved']:,} moved, {counts['copied']:,} copied."
            if stopped:
                job.stop_asked, job.message = True, f"Stopped: {did} Press the button again to go on."
            elif problems:
                raise music_fix.FixError(f"{did} {cm.plural(len(problems), 'file')} didn't work"
                                         + (f". {LOCKED}" if is_locked(job) else " (see Details)."))
            elif not fits:
                raise music_fix.FixError(f"{did} There isn't enough room on the card to copy the rest: see below.")
            else:
                now = self.card["view"]
                job.message = "Done: " + did + (
                    " The card has the same music as your server now." if now["matches"]
                    else " Everything you chose is on the card." if copies and not now["copies"] else "")
        return self.start_card("Updating the card", work)

    def copy_to_card(self, job, s, plan, pc, copies, copied, failed):
        total = sum(plan.files[f][0] for f in copies)
        sent, names, title = [0], set(), "Copying songs to the card"
        sd_card.clear_temp(s["card"])
        sd_card.temp_folder(s["card"])
        temp = os.path.join(s["card"], sd_card.TEMP_DIR)

        def on_bytes(n):
            sent[0] += n
            self.card_step(job, title, sent[0] >> 20, max(1, total >> 20), "MB")

        def place(part, f):
            sd_card.put_in_place(s["card"], part, f, *plan.files[f], names)
            copied(f)
        downloads = [f for f in copies if f not in plan.on_pc]
        for f in copies:
            if f not in plan.on_pc:
                continue
            p, part = plan.on_pc[f], sd_card.full(s["card"], sd_card.TEMP_DIR + "/copy.part")
            try:
                src = sd_card.full(s["local"], p)
                st = os.stat(src)
                if (st.st_size, int(st.st_mtime)) != pc[p]:
                    raise OSError(5, "It changed on this PC in the meantime: compare again")
                on_bytes(0)
                sd_card.copy_file(src, part, on_bytes)
                place(part, f)
            except OSError as e:
                if not os.path.isdir(s["card"]):
                    raise music_fix.FixError("The card is gone. Put it back in and compare again.")
                failed(f, e)
        if not downloads:
            return
        self.card_step(job, "Downloading songs from the server", 0, len(downloads))
        parts = [(f, os.path.join(temp, f"{i}.part")) for i, f in enumerate(downloads)]
        got = [0]

        def line(text):
            if re.search(r"\|\s*100\s*%\s*$", text):
                got[0] += 1
                job.progress = [min(got[0], len(downloads)), len(downloads)]
        lines = sd_card.download_lines(s["remote"], sd_card.link_folder(), [(plan.origin(f), part) for f, part in parts])
        script = script_file(s["site"], lines, on_error="continue")
        try:
            job.run([find_winscp(s), "/script=" + short_path(script), "/nointeractiveinput"], line)
        finally:
            os.remove(script)
        # WinSCP also says it went well when a file wasn't there, so each one is looked at. After a Stop,
        # the ones that are complete still count.
        for f, part in parts:
            try:
                if not os.path.isfile(part):
                    if not job.stop_asked:
                        raise FileNotFoundError(2, "It didn't arrive from the server")
                elif not job.stop_asked or os.path.getsize(part) == plan.files[f][0]:
                    place(part, f)
            except OSError as e:
                if not os.path.isdir(s["card"]):
                    raise music_fix.FixError("The card is gone. Put it back in and compare again.")
                failed(f, e)

    def start_card_remove(self):
        """Removes the songs that were shown as not on the server or this PC, after asking the server once more."""
        def work(job, s):
            self.card_step(job, "Checking the card")
            shown = self.shown_card(s)
            plan, damaged = shown["plan"], shown["damaged"]
            server = self.server_list(job, s)
            there = {sd_card.key(f) for f in sd_card.card_names(sorted(server), self.choice.names)}
            go = [f for f in plan.extras if sd_card.key(f) not in there]
            removed, problems = [], []
            self.card_step(job, "Removing songs from the card", 0, len(go))

            def done(f):
                removed.append(f)
                card_log("I", f"removed {f}")
                job.progress = [len(removed), len(go)]

            def failed(f, e):
                problems.append(f)
                card_log("E", f"{f}: {e}")
                job.add(f"Couldn't remove {f}: {getattr(e, 'strerror', None) or e}")
            self.card = None
            sd_card.remove_files(s["card"], go, done, failed, lambda: job.stop_asked)
            stopped, job.stop_asked = job.stop_asked, False
            self.look_at_card(job, s, server, damaged)
            job.stop_asked = stopped
            did = f"{cm.plural(len(removed), 'file')} removed from the card."
            if problems:
                raise music_fix.FixError(f"{did} {cm.plural(len(problems), 'file')} couldn't be removed (see Details).")
            job.message = ("Stopped: " if stopped else "Done: ") + did
        return self.start_card("Removing songs from the card", work)

    def start_install_mutagen(self):
        def work(job):
            code = job.run([python_exe(), "-m", "pip", "install", "--user", "mutagen"])
            if code != 0:
                raise music_fix.FixError("Couldn't install mutagen (see Details).")
            job.message = "Installed. Close Music Tools and open it again to use it."
        return self.start("install", "Installing mutagen", work)


def card_log(level, text):
    """What happened to the card, one line each. At 5 MB it starts a new file and keeps the one before."""
    try:
        os.makedirs(DATA_DIR, exist_ok=True)
        if os.path.isfile(CARD_LOG) and os.path.getsize(CARD_LOG) > 5 << 20:
            os.replace(CARD_LOG, CARD_LOG + ".old")
        with open(CARD_LOG, "a", encoding="utf-8", errors="replace") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + f"{level} card: {text}\n")
    except OSError:
        pass  # a log that's open elsewhere mustn't stop the card halfway


def python_exe():
    """python.exe (with a console-less pythonw.exe running us, pip still wants the console one)."""
    exe = sys.executable
    if exe.lower().endswith("pythonw.exe"):
        console = exe[:-len("pythonw.exe")] + "python.exe"
        if os.path.isfile(console):
            return console
    return exe


def pick(kind, start):
    """A folder or file picker (tkinter, in its own process so it can't upset the server)."""
    code = ("import sys,tkinter as t,tkinter.filedialog as f\n"
            "r=t.Tk();r.withdraw();r.attributes('-topmost',True)\n"
            "k,s=sys.argv[1],sys.argv[2]\n"
            "y=[('Key files','*.ppk')] if k=='key' else [('Programs','*.exe *.com'),('All files','*.*')]\n"
            "p=f.askdirectory(initialdir=s or None,title='Choose a folder') if k=='folder' else "
            "f.askopenfilename(initialdir=s or None,title='Choose your key' if k=='key' else 'Choose the program',filetypes=y)\n"
            "print(p or '')")
    try:
        out = subprocess.run([sys.executable, "-c", code, kind, start or ""], capture_output=True,
                             timeout=600, creationflags=NO_WINDOW)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    path = decode(out.stdout).strip()
    return os.path.normpath(path) if path else ""


def make_shortcut():
    """'Music Tools' on the desktop, starting this without a console window."""
    if not WINDOWS:
        raise music_fix.FixError("Shortcuts are made on Windows only.")
    exe = sys.executable
    if exe.lower().endswith("python.exe") and os.path.isfile(exe[:-len("python.exe")] + "pythonw.exe"):
        exe = exe[:-len("python.exe")] + "pythonw.exe"
    icon = first_file([os.path.join(HERE, "windows", "music-tools.ico"), os.path.join(HERE, "music-tools.ico")])
    env = dict(os.environ, MT_TARGET=exe, MT_ARGS=f'"{os.path.abspath(__file__)}"', MT_DIR=HERE,
               MT_ICON=icon or exe)
    ps = ("$d=[Environment]::GetFolderPath('Desktop');"
          "$s=(New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path $d 'Music Tools.lnk'));"
          "$s.TargetPath=$env:MT_TARGET;$s.Arguments=$env:MT_ARGS;$s.WorkingDirectory=$env:MT_DIR;"
          "$s.IconLocation=$env:MT_ICON;$s.Description='Check and upload music';$s.Save()")
    r = subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", ps],
                       env=env, capture_output=True, creationflags=NO_WINDOW)
    if r.returncode != 0:
        raise music_fix.FixError("Couldn't make the shortcut: " + decode(r.stderr).strip()[:300])


def open_in_terminal(server):
    if not WINDOWS:
        raise music_fix.FixError("This opens a Windows terminal.")
    subprocess.Popen(["cmd", "/c", "start", "Server check", "cmd", "/k", "ssh", server,
                      "~/linked-player-tools/check-music"], creationflags=NO_WINDOW)


def show_file(path):
    if WINDOWS and os.path.exists(path):
        subprocess.Popen(["explorer", "/select,", os.path.normpath(path)])
    elif WINDOWS and os.path.isdir(os.path.dirname(path)):
        os.startfile(os.path.dirname(path))  # noqa: S606 - a folder of ours
    else:
        raise music_fix.FixError("There's nothing there yet.")


# ---------- the web server ----------

def serve(tools, port=0, open_window=True):
    token = secrets.token_urlsafe(24)

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _host_ok(self):
            return (self.headers.get("Host") or "").split(":")[0] in ("127.0.0.1", "localhost")

        def _send(self, code, body, kind="application/json"):
            data = body.encode("utf-8", errors="replace")  # a name on the server can hold bytes that aren't text
            self.send_response(code)
            self.send_header("Content-Type", kind + "; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Frame-Options", "SAMEORIGIN")
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if not self._host_ok():
                return self._send(403, "Forbidden", "text/plain")
            path, _, query = self.path.partition("?")
            if path == "/":
                return self._send(200, APP_HTML.replace("__TOKEN__", token), "text/html")
            if path == "/check" and secrets.compare_digest(dict(
                    p.split("=", 1) for p in query.split("&") if "=" in p).get("key", ""), token):
                with tools.library_lock:
                    lib = tools.library
                if lib is None:
                    return self._send(404, "Not checked yet", "text/plain")
                with lib.lock:
                    data = lib.data()
                data["token"] = token
                return self._send(200, cm.render_html(data), "text/html")
            return self._send(404, "Not found", "text/plain")

        def do_POST(self):
            if not self._host_ok():
                return self._send(403, "{}")
            try:
                length = min(int(self.headers.get("Content-Length") or 0), 1 << 20)
                req = json.loads(self.rfile.read(length) or b"{}")
            except ValueError:
                return self._send(400, json.dumps({"ok": False, "message": "Bad request."}))
            if not secrets.compare_digest(str(req.get("token", "")), token):
                return self._send(403, json.dumps({"ok": False, "message": "This window is from an earlier run. Close it and open Music Tools again."}))
            tools.last_seen = time.time()
            if self.path != "/api/bye":
                tools.bye_at = None  # the window is still there (a reload says bye, then comes back)
            try:
                out = self.route(self.path, req)
            except music_fix.FixError as e:
                out = {"ok": False, "message": str(e)}
            except Exception as e:  # noqa: BLE001 - tell the page instead of dropping the connection
                out = {"ok": False, "message": f"Something went wrong: {e}"}
            self._send(200, json.dumps(out, ensure_ascii=False))

        def route(self, path, req):
            ok = {"ok": True}
            if path == "/api/ping":
                return ok
            if path == "/api/bye":
                tools.bye_at = time.time()
                return ok
            if path == "/api/state":
                out = dict(ok, **tools.status())
                job = tools.job
                out["job"] = job.view(int(req.get("since", 0))) if job else None
                return out
            if path == "/api/settings":
                new = req.get("settings") or {}
                for key, default in DEFAULTS.items():
                    if key in new:
                        tools.settings[key] = bool(new[key]) if isinstance(default, bool) else str(new[key]).strip()
                if re.fullmatch("[A-Za-z]:", tools.settings["card"]):
                    tools.settings["card"] += "\\"  # "E:" alone isn't the card but "wherever we are on E:"
                save_settings(tools.settings)
                return dict(ok, **tools.status())
            if path == "/api/pick":
                start = str(req.get("start") or "")
                return dict(ok, path=pick(req.get("kind") if req.get("kind") in ("folder", "key") else "file", start))
            if path == "/api/unlock":
                return dict(ok, opened=unlock_key(tools.settings))
            if path == "/api/check":
                tools.start_check()
                return ok
            if path == "/api/preview":
                tools.start_preview(bool(req.get("tags")))
                return ok
            if path == "/api/upload":
                tools.start_upload()
                return ok
            if path == "/api/server":
                tools.start_server_check()
                return ok
            if path == "/api/card":
                tools.start_card_compare(bool(req.get("full")))
                return ok
            if path == "/api/cardlist":
                return dict(ok, **tools.card_list())
            if path == "/api/cardchoice":
                tools.choose_for_card(req.get("id"), bool(req.get("on")), req.get("side"), req.get("files") or ())
                return dict(ok, card=tools.card["view"])
            if path == "/api/cardupdate":
                tools.start_card_update()
                return ok
            if path == "/api/cardremove":
                tools.start_card_remove()
                return ok
            if path == "/api/cardlog":
                show_file(CARD_LOG)
                return ok
            if path == "/api/terminal":
                tools.need("ssh")
                open_in_terminal(tools.settings["ssh"])
                return ok
            if path == "/api/stop":
                if tools.job:
                    tools.job.stop()
                return ok
            if path == "/api/mutagen":
                tools.start_install_mutagen()
                return ok
            if path == "/api/shortcut":
                make_shortcut()
                return dict(ok, message="“Music Tools” is on your desktop.")
            if path == "/api/showlog":
                show_file(tools.settings["log"])
                return ok
            # The check page's own buttons (it runs inside the Check & fix page).
            lib = tools.library
            if lib is None:
                raise music_fix.FixError("Check your music first.")
            if path == "/api/fix":
                return lib.fix(req)
            if path == "/api/undo":
                return lib.undo_last()
            if path == "/api/recheck":
                with lib.lock:
                    lib.full_check()
                    return dict(ok, data=lib.data())
            raise music_fix.FixError("Unknown request.")

    server = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
    url = f"http://127.0.0.1:{server.server_address[1]}/"
    os.makedirs(DATA_DIR, exist_ok=True)
    with open(INSTANCE_FILE, "w", encoding="utf-8") as f:
        json.dump({"url": url, "pid": os.getpid()}, f)

    def watchdog():
        while True:
            time.sleep(5)
            if tools.busy():
                continue
            quiet = time.time() - tools.last_seen
            closed = tools.bye_at is not None and time.time() - tools.bye_at > 8
            if closed or quiet > QUIET_EXIT_S:
                server.shutdown()
                return
    threading.Thread(target=watchdog, daemon=True).start()
    print(f"Music Tools: {url}")
    if open_window:
        open_app_window(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        try:
            with open(INSTANCE_FILE, encoding="utf-8") as f:
                if json.load(f).get("pid") == os.getpid():
                    os.remove(INSTANCE_FILE)
        except (OSError, ValueError):
            pass


def open_app_window(url):
    edge = find_edge()
    if edge:
        try:
            subprocess.Popen([edge, f"--app={url}", "--window-size=1180,860"], creationflags=NO_WINDOW)
            return
        except OSError:
            pass
    webbrowser.open(url)


def already_running():
    """The URL of a Music Tools that's still running (then this one just opens its window)."""
    try:
        with open(INSTANCE_FILE, encoding="utf-8") as f:
            url = json.load(f)["url"]
        with urllib.request.urlopen(url, timeout=2) as r:
            if r.status == 200 and b"Music Tools" in r.read(400):
                return url
    except (OSError, ValueError, KeyError):
        pass
    return None


def fatal(text):
    os.makedirs(DATA_DIR, exist_ok=True)
    with open(ERROR_LOG, "a", encoding="utf-8") as f:
        f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + text + "\n")
    if WINDOWS:
        import ctypes
        ctypes.windll.user32.MessageBoxW(None, text[-1500:], "Music Tools", 0x10)
    else:
        print(text, file=sys.stderr)


def main():
    args = sys.argv[1:]
    open_window = "--no-window" not in args
    port = int(args[args.index("--port") + 1]) if "--port" in args else 0
    url = already_running() if open_window else None
    if url:
        open_app_window(url)
        return 0
    serve(Tools(), port=port, open_window=open_window)
    return 0


APP_HTML = r"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Music Tools</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
:root{color-scheme:light dark;--bg:#f2f2f7;--side:#e9e9ee;--card:#fff;--ink:#1c1c1e;--mut:#6c6c70;--sep:#d8d8dc;
--chip:#e5e5ea;--accent:#fa2d48;--ok:#248a3d;--warn:#c93400;--blue:#007aff}
@media(prefers-color-scheme:dark){:root{--bg:#000;--side:#161618;--card:#1c1c1e;--ink:#f2f2f7;--mut:#98989f;
--sep:#38383a;--chip:#2c2c2e;--accent:#ff375f;--ok:#30d158;--warn:#ff9f0a;--blue:#0a84ff}}
*{box-sizing:border-box}
[hidden]{display:none!important}
.grow{flex:1;min-width:0}
html,body{height:100%}
body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.45 "Segoe UI",-apple-system,system-ui,sans-serif;
display:grid;grid-template-columns:220px 1fr;overflow:hidden}
nav{background:var(--side);padding:22px 12px;display:flex;flex-direction:column;gap:2px;border-right:1px solid var(--sep)}
nav h1{font-size:15px;margin:0 10px 14px;color:var(--mut);font-weight:600;letter-spacing:.02em}
nav button{all:unset;display:flex;align-items:center;gap:11px;padding:9px 10px;border-radius:9px;cursor:pointer;font-size:15px}
nav button:hover{background:var(--chip)}
nav button[aria-current=true]{background:var(--accent);color:#fff}
nav button svg{width:19px;height:19px;flex:none}
nav button .dot{margin-left:auto;width:8px;height:8px;border-radius:50%;background:var(--accent);display:none}
nav button[aria-current=true] .dot{background:#fff}
nav button.running .dot{display:block;animation:pulse 1s infinite alternate}
@keyframes pulse{from{opacity:.25}to{opacity:1}}
nav .foot{margin-top:auto;color:var(--mut);font-size:12px;padding:0 10px}
main{overflow:auto;height:100vh}
section{display:none;padding:30px 34px 60px;max-width:920px;animation:in .18s ease-out}
section.show{display:block}
section.full{max-width:none;padding:0;height:100%;flex-direction:column}
section.full.show{display:flex}
@keyframes in{from{opacity:0;transform:translateY(6px)}to{opacity:1;transform:none}}
h2{font-size:30px;margin:0 0 4px;letter-spacing:-.02em}
.sub{color:var(--mut);margin:0 0 22px}
.card{background:var(--card);border-radius:14px;padding:16px 18px;margin-bottom:14px}
.card h3{margin:0 0 4px;font-size:16px}
.card p{margin:0;color:var(--mut);font-size:13.5px}
.row{display:flex;align-items:center;gap:12px}
.row .grow{flex:1;min-width:0}
.btn{border:0;border-radius:10px;padding:9px 18px;font:inherit;font-weight:600;cursor:pointer;background:var(--accent);color:#fff;
transition:transform .08s,opacity .15s}
.btn:active{transform:scale(.97)}
.btn.alt{background:var(--chip);color:var(--ink);font-weight:500}
.btn.small{padding:6px 12px;font-size:13.5px}
.btn:disabled{opacity:.45;cursor:default;transform:none}
.steps{counter-reset:step}
.step{display:grid;grid-template-columns:30px 1fr auto;gap:12px;align-items:center}
.step+.step{border-top:1px solid var(--sep);margin-top:12px;padding-top:12px}
.step .wide{grid-column:2/4}
.num{width:26px;height:26px;border-radius:50%;background:var(--chip);display:grid;place-items:center;font-size:13px;font-weight:700}
.num.done{background:var(--ok);color:#fff}
.switch{appearance:none;width:44px;height:26px;border-radius:13px;background:var(--chip);position:relative;cursor:pointer;
transition:background .2s;flex:none;margin:0}
.switch::after{content:"";position:absolute;top:3px;left:3px;width:20px;height:20px;border-radius:50%;background:#fff;
box-shadow:0 1px 3px #0004;transition:left .2s}
.switch:checked{background:var(--ok)}
.switch:checked::after{left:21px}
.tiles{display:grid;grid-template-columns:repeat(3,1fr);gap:12px;margin:14px 0}
.tile{background:var(--card);border-radius:14px;padding:14px 16px}
.tile b{display:block;font-size:30px;font-variant-numeric:tabular-nums;line-height:1.1}
.tile span{color:var(--mut);font-size:13px}
.tile.warn b{color:var(--warn)}
.list{background:var(--card);border-radius:14px;overflow:hidden;margin-bottom:14px}
.list h4{margin:0;padding:12px 16px 6px;font-size:13px;color:var(--mut);text-transform:uppercase;letter-spacing:.04em}
.item{display:flex;gap:10px;padding:8px 16px;border-top:1px solid var(--sep);font-size:14px}
.item span:first-child{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.item span:last-child{color:var(--mut);font-variant-numeric:tabular-nums}
.more{padding:8px 16px;border-top:1px solid var(--sep);color:var(--mut);font-size:13px}
.bar{height:6px;border-radius:3px;background:var(--chip);overflow:hidden;margin:10px 0 4px}
.bar i{display:block;height:100%;background:var(--accent);border-radius:3px;transition:width .3s}
.bar.spin i{width:30%!important;animation:spin 1.1s ease-in-out infinite}
@keyframes spin{from{margin-left:-30%}to{margin-left:100%}}
.status{display:flex;align-items:center;gap:10px;font-size:14px}
.status.failed{color:var(--warn)}
.status.done{color:var(--ok)}
details{margin-top:10px}
summary{cursor:pointer;color:var(--mut);font-size:13px}
pre{background:var(--chip);border-radius:10px;padding:10px 12px;font:12.5px/1.5 Consolas,ui-monospace,monospace;
max-height:300px;overflow:auto;white-space:pre-wrap;word-break:break-all;margin:8px 0 0}
pre.tall{max-height:none;min-height:200px}
label.field{display:block;margin-top:14px;font-size:13px;color:var(--mut)}
label.field:first-of-type{margin-top:0}
.field-row{display:flex;gap:8px;margin-top:5px}
input[type=text]{flex:1;min-width:0;font:inherit;padding:8px 12px;border-radius:9px;border:1px solid var(--sep);background:var(--bg);color:var(--ink)}
input[type=text]:focus{outline:2px solid var(--blue);outline-offset:-1px}
.tool{display:flex;align-items:center;gap:12px;padding:10px 0}
.tool+.tool{border-top:1px solid var(--sep)}
.tool .mark{width:22px;height:22px;border-radius:50%;display:grid;place-items:center;color:#fff;font-size:13px;font-weight:700;flex:none}
.mark.yes{background:var(--ok)}.mark.no{background:var(--warn)}
.tool small{display:block;color:var(--mut);font-size:12.5px;word-break:break-all}
a{color:var(--blue)}
.empty{text-align:center;padding:70px 20px;color:var(--mut)}
.empty svg{width:56px;height:56px;color:var(--accent);margin-bottom:10px}
.empty h3{color:var(--ink);font-size:20px;margin:0 0 6px}
iframe{border:0;flex:1;width:100%;background:var(--bg)}
.toast{position:fixed;left:50%;bottom:24px;transform:translateX(-50%) translateY(20px);background:var(--ink);color:var(--bg);
padding:10px 18px;border-radius:12px;opacity:0;transition:.25s;pointer-events:none;max-width:560px;font-size:14px}
.toast.show{opacity:1;transform:translateX(-50%)}
.toast.bad{background:var(--warn);color:#fff}
.check{display:flex;align-items:center;gap:8px;margin-top:8px;font-size:13.5px;color:var(--mut);cursor:pointer}
.check input{margin:0;accent-color:var(--accent)}
.seg{display:flex;gap:2px;background:var(--chip);border-radius:10px;padding:2px;margin:12px 0 10px}
.seg button{all:unset;flex:1;text-align:center;padding:6px 8px;border-radius:8px;font-size:13.5px;cursor:pointer;transition:background .15s}
.seg button[aria-pressed=true]{background:var(--card);font-weight:600;box-shadow:0 1px 3px #0003}
@media(prefers-color-scheme:dark){.seg button[aria-pressed=true]{background:#636366}}
.seg button:focus-visible,.pick .open:focus-visible{outline:2px solid var(--blue)}
.pick{margin:10px -18px -16px;border-top:1px solid var(--sep);max-height:460px;overflow:auto;border-radius:0 0 14px 14px}
.pick .p{display:flex;align-items:center;gap:10px;min-height:38px;padding:5px 18px;border-bottom:1px solid var(--sep);font-size:14px}
.pick .p:last-child{border-bottom:0}
.pick .p2{padding-left:44px}.pick .p3{padding-left:72px;font-size:13.5px}
.pick .p1 .open{font-weight:600}
.pick input{width:17px;height:17px;margin:0;flex:none;accent-color:var(--accent);cursor:pointer}
.pick .open{all:unset;flex:1;min-width:0;cursor:pointer;display:flex;align-items:center;gap:8px}
.pick .open svg{width:10px;height:10px;flex:none;color:var(--mut);transition:transform .15s}
.pick .open[aria-expanded=true] svg{transform:rotate(90deg)}
.pick .t{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.pick label{flex:1;min-width:0;cursor:pointer}
.pick small{display:block;color:var(--mut);font-size:12.5px;overflow-wrap:anywhere}
.pick .n{color:var(--mut);font-size:13px;font-variant-numeric:tabular-nums;white-space:nowrap}
.pick .none{padding:26px 18px;text-align:center;color:var(--mut);font-size:14px}
.note{font-size:13px;color:var(--mut);margin-top:10px}
</style></head><body>
<nav>
  <h1>MUSIC TOOLS</h1>
  <button data-page="check"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 11l3 3 8-8"/><path d="M20 12v6a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h9"/></svg>Check &amp; fix<i class="dot"></i></button>
  <button data-page="upload"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M16 16l-4-4-4 4"/><path d="M12 12v9"/><path d="M20.4 18.4A5 5 0 0 0 18 9h-1.3A8 8 0 1 0 3 16.3"/></svg>Upload<i class="dot"></i></button>
  <button data-page="card"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6z"/><path d="M10 6v3M13 6v3M16 6v3"/></svg>SD card<i class="dot"></i></button>
  <button data-page="server"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="7" rx="2"/><rect x="3" y="13" width="18" height="7" rx="2"/><path d="M7 7.5h.01M7 16.5h.01"/></svg>Server check<i class="dot"></i></button>
  <button data-page="settings"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/></svg>Settings<i class="dot"></i></button>
  <div class="foot">Close this window when you're done.</div>
</nav>
<main>
  <section id="check" class="full">
    <div id="check-empty" class="empty">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><circle cx="9" cy="18" r="3"/><circle cx="19" cy="16" r="3"/><path d="M12 18V5l10-2v13"/></svg>
      <h3>Check your music</h3>
      <p>Looks at every album in <b id="check-folder">your music folder</b>: file and folder names, covers and tags.<br>
      Then fix what it finds with one click each. Every change can be undone.</p>
      <p style="margin-top:18px"><button class="btn" id="check-go">Check my music</button></p>
      <div id="check-progress" style="max-width:360px;margin:18px auto 0" hidden>
        <div class="bar"><i id="check-bar" style="width:0"></i></div>
        <div id="check-count" style="font-size:13px"></div>
      </div>
    </div>
    <iframe id="report" title="Music check" hidden></iframe>
  </section>

  <section id="upload">
    <h2>Upload</h2>
    <p class="sub">Makes the server's music folder the same as the one on this PC. You see what would change before anything is sent.</p>
    <div class="card steps">
      <div class="step">
        <div class="num" id="n1">1</div>
        <div><h3>Volume leveling tags</h3><p id="tags-note">Adds ReplayGain tags to songs that don't have them yet (the sound isn't changed), so every app can even out loud and quiet songs.</p></div>
        <input type="checkbox" class="switch" id="tags" aria-label="Add volume leveling tags">
      </div>
      <div class="step">
        <div class="num" id="n2">2</div>
        <div><h3>See what would change</h3><p>Compares this PC with the server. Nothing is sent yet.</p></div>
        <button class="btn" id="preview-go">Compare</button>
      </div>
      <div class="step">
        <div class="num" id="n3">3</div>
        <div><h3>Upload</h3><p id="upload-note">Sends new and changed files, and removes from the server what's no longer on this PC.</p></div>
        <button class="btn" id="upload-go" disabled>Upload</button>
      </div>
    </div>
    <div id="upload-job"></div>
    <div id="preview-out"></div>
  </section>

  <section id="card">
    <h2>SD card</h2>
    <p class="sub">Puts your music on your music player's card, in the same folders as on your server. You choose what goes on it, and see what's different before anything changes.</p>
    <div class="card steps">
      <div class="step">
        <div class="num" id="c1">1</div>
        <div class="wide"><h3>Your card</h3><p>Put it in this PC, or connect the player with its cable. Choose the folder that holds all its music, or the card itself.</p>
          <div class="field-row"><input type="text" id="s-card" placeholder="E:\" aria-label="The card's music folder"><button class="btn alt small" data-pick="card">Choose…</button></div></div>
      </div>
      <div class="step">
        <div class="num" id="c2">2</div>
        <div><h3>See what's different</h3><p>Compares the card with <span id="card-remote">the server's music folder</span>. Nothing changes yet.</p>
          <label class="check"><input type="checkbox" id="card-full"> Also read every song to the end, to find damaged ones (slow)</label></div>
        <button class="btn" id="card-go">Compare</button>
      </div>
      <div class="step">
        <div class="num" id="c3">3</div>
        <div><h3>Choose, then update the card</h3><p id="card-note">Tick what you want below. This moves songs to the right folders, then copies what's ticked.</p></div>
        <button class="btn" id="card-update" disabled>Update</button>
      </div>
      <div class="step">
        <div class="num" id="c4">4</div>
        <div><h3>Remove what's not on the server or this PC</h3><p>Only the songs listed below, and it asks first.</p></div>
        <button class="btn alt" id="card-remove" disabled>Remove</button>
      </div>
    </div>
    <div id="card-job"></div>
    <div id="card-out"></div>
    <div class="card" id="card-pick" hidden>
      <h3>Choose what goes on the card</h3>
      <p id="pick-sum"></p>
      <div class="seg" id="pick-sides"></div>
      <p id="pick-about"></p>
      <div class="field-row"><input type="text" id="pick-find" placeholder="Search artists, albums and songs" aria-label="Search"><button class="btn alt small" id="pick-all">All</button><button class="btn alt small" id="pick-none">None</button></div>
      <div class="pick" id="pick-list"></div>
    </div>
    <div id="card-more"></div>
    <p class="note">Afterwards, eject the card in Windows, then let the player scan its music again. Playlists and favorites you made on the player itself may lose songs that moved. <a href="#" id="card-log">Show the card's log</a></p>
  </section>

  <section id="server">
    <h2>Server check</h2>
    <p class="sub">Runs the same check on the server, over SSH. The server also does this by itself a minute after each upload.</p>
    <div class="card"><div class="row">
      <div class="grow"><h3 id="server-who">The server</h3><p>Lists albums whose names, covers or tags need fixing.</p></div>
      <button class="btn alt" id="server-term" hidden>Open in a terminal</button>
      <button class="btn" id="server-go">Check now</button>
    </div></div>
    <div id="server-job"></div>
  </section>

  <section id="settings">
    <h2>Settings</h2>
    <p class="sub">Saved on this PC and used by every page.</p>
    <div class="card">
      <label class="field">Music folder on this PC (your Lossless folder)
        <div class="field-row"><input type="text" id="s-local" placeholder="D:\Music\Lossless"><button class="btn alt small" data-pick="local">Choose…</button></div></label>
      <label class="field">WinSCP site (as saved in WinSCP, with its password or key)
        <div class="field-row"><input type="text" id="s-site" placeholder="Music server"></div></label>
      <label class="field">Music folder on the server
        <div class="field-row"><input type="text" id="s-remote" placeholder="/home/you/Music/Lossless"></div></label>
      <label class="field">Server login for the server check (user@server)
        <div class="field-row"><input type="text" id="s-ssh" placeholder="you@your-server"></div></label>
      <p class="note" id="saved-note">Changes are saved as you type.</p>
    </div>
    <div class="card" id="tools-card"></div>
    <div id="install-job"></div>
    <div class="card"><div class="row">
      <div class="grow"><h3>Changes log</h3><p>Every rename and tag fix made from Check &amp; fix: <span id="log-path"></span></p></div>
      <button class="btn alt" id="show-log">Show</button>
    </div></div>
    <div class="card"><div class="row">
      <div class="grow"><h3>Desktop shortcut</h3><p>Open Music Tools from your desktop, without the black window.</p></div>
      <button class="btn alt" id="shortcut">Add to desktop</button>
    </div></div>
  </section>
</main>
<div class="toast" id="toast"></div>
<script>
const TOKEN="__TOKEN__";
const $=id=>document.getElementById(id);
const esc=s=>String(s).replace(/[&<>"]/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;"}[c]));
const plural=(n,w)=>n.toLocaleString()+" "+w+(n===1?"":"s");
let openDetails=false, S=null, job=null, seq=0, lines=[], page=localStorage.getItem("page")||"check", polling=false, reportShownFor=null;

async function api(path,body={}){
  try{
    const r=await fetch(path,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({...body,token:TOKEN})});
    const j=await r.json();
    if(!j.ok){toast(j.message||"That didn't work.",true);return null}
    return j;
  }catch(e){toast("Music Tools has stopped. Open it again.",true);return null}
}
let toastTimer;
function toast(text,bad,ms){const t=$("toast");t.textContent=text;t.className="toast show"+(bad?" bad":"");
  clearTimeout(toastTimer);toastTimer=setTimeout(()=>t.className="toast"+(bad?" bad":""),ms||(bad?6000:3000))}

function show(p){page=p;localStorage.setItem("page",p);
  document.querySelectorAll("nav button").forEach(b=>b.setAttribute("aria-current",b.dataset.page===p));
  document.querySelectorAll("section").forEach(s=>s.classList.toggle("show",s.id===p))}
document.querySelectorAll("nav button").forEach(b=>b.onclick=()=>show(b.dataset.page));

async function refresh(){
  const j=await api("/api/state",{since:seq});if(!j)return;
  S=j;
  if(j.job){
    if(!job||job.kind!==j.job.kind||j.job.seq<seq||(job.state!=="running"&&j.job.state==="running"&&job.title!==j.job.title)){lines=[]}
    const fresh=j.job.lines; if(j.job.seq<seq)lines=fresh; else lines=lines.concat(fresh).slice(-3000);
    seq=j.job.seq; job=j.job;
  }
  render();
  const running=job&&job.state==="running";
  if(running&&!polling){polling=true;setTimeout(()=>{polling=false;refresh()},600)}
}

function jobView(kind){
  if(!job||job.kind!==kind&&!(kind==="upload"&&job.kind==="preview"))return "";
  const p=job.progress, run=job.state==="running";
  let bar="";
  if(run){bar=p&&p[1]>0?`<div class="bar"><i style="width:${Math.round(100*p[0]/p[1])}%"></i></div>`:`<div class="bar spin"><i></i></div>`}
  const count=run&&p?(p[1]>0?`${p[0].toLocaleString()} of ${p[1].toLocaleString()}${p[2]?" "+p[2]:""}`:(job.kind==="preview"?plural(p[0],"album")+" tagged so far":"")):"";
  const msg=run?esc(job.title)+"…":esc(job.message||(job.state==="done"?"Done.":job.state==="stopped"?"Stopped.":"It didn't work."));
  return `<div class="card"><div class="status ${run?"":job.state}"><div class="grow">${msg}${count?` <span style="color:var(--mut)">· ${count}</span>`:""}</div>
  ${run?`<button class="btn alt small" onclick="api('/api/stop')">Stop</button>`:""}
  ${!run&&job.kind==="upload"&&job.state==="done"&&S.settings.ssh?`<button class="btn alt small" onclick="checkServer()">Check the server now</button>`:""}
  ${!run&&job.result&&job.result.locked?`<button class="btn small" onclick="unlockKey()">Unlock key</button>`:""}</div>${bar}
  <details ${openDetails?"open":""} ontoggle="openDetails=this.open"><summary>Details</summary><pre id="log-${kind}">${esc(lines.join("\n"))}</pre></details></div>`;
}

function render(){
  if(!S)return;
  const s=S.settings, t=S.tools, running=job&&job.state==="running";
  document.querySelectorAll("nav button").forEach(b=>b.classList.toggle("running",!!running&&(b.dataset.page===job.kind||(b.dataset.page==="upload"&&job.kind==="preview")||(b.dataset.page==="check"&&job.kind==="check")||(b.dataset.page==="settings"&&job.kind==="install"))));
  document.querySelectorAll(".btn:not(.keep)").forEach(b=>{if(b.closest(".card")||b.id==="check-go")b.disabled=!!running});

  // Check & fix
  $("check-folder").textContent=s.local||"your music folder";
  const checking=running&&job.kind==="check";
  if(S.checked&&!checking){
    $("check-empty").hidden=true;$("report").hidden=false;
    if(reportShownFor!==S.checkGen){reportShownFor=S.checkGen;$("report").src="/check?key="+encodeURIComponent(TOKEN)}
  }else{
    $("check-empty").hidden=false;$("report").hidden=true;
    $("check-go").disabled=!!running;
    $("check-progress").hidden=!checking;
    if(checking){const p=job.progress;
      $("check-bar").style.width=p&&p[1]?Math.round(100*p[0]/p[1])+"%":"0";
      $("check-count").textContent=p&&p[1]?`${p[0].toLocaleString()} of ${plural(p[1],"folder")}`:"Finding your albums…"}
    if(job&&job.kind==="check"&&job.state==="failed")toastOnce(job.message);
  }

  // Upload
  const tagsOn=$("tags");
  if(document.activeElement!==tagsOn)tagsOn.checked=!!s.replaygain;
  $("tags-note").innerHTML=t.rsgain||!s.replaygain?"Adds ReplayGain tags to songs that don't have them yet (the sound isn't changed), so every app can even out loud and quiet songs.":
    `Needs rsgain, which isn't on this PC yet: see <a href="#" onclick="show('settings');return false">Settings</a>. Or switch this off for now.`;
  const pv=S.preview, keyNow=JSON.stringify([s.local,s.site,s.remote]);
  const fresh=pv&&JSON.stringify(pv.key)===keyNow;
  $("n1").classList.toggle("done",!!fresh&&!!s.replaygain);
  $("n2").classList.toggle("done",!!fresh);
  const n=fresh?pv.new+pv.changed:0;
  $("upload-go").disabled=!!running||!fresh||(pv.nothing&&!pv.unread);
  $("upload-go").textContent=fresh&&!pv.unread&&!pv.nothing?("Upload "+plural(n,"file")+(pv.removed?` and remove ${pv.removed.toLocaleString()}`:"")):"Upload";
  $("n3").classList.toggle("done",job&&job.kind==="upload"&&job.state==="done");
  $("upload-job").innerHTML=jobView("upload");
  $("preview-out").innerHTML=fresh?previewView(pv):"";

  // SD card
  const c=S.card&&JSON.stringify(S.card.key)===JSON.stringify([s.card,s.local,s.site,s.remote])?S.card:null;
  const todo=c?c.moves+(c.fits?c.copies:0):0;
  $("card-remote").textContent=s.remote||"the server's music folder";
  $("card-go").disabled=!!running||!s.card;
  $("card-update").disabled=!!running||!todo;
  $("card-update").textContent=!todo?"Update":[c.moves?`Move ${c.moves.toLocaleString()}`:"",c.fits&&c.copies?`${c.moves?"copy":"Copy"} ${c.copies.toLocaleString()}`:""].filter(Boolean).join(", ");
  $("card-remove").disabled=!!running||!c||!c.extras;
  $("card-remove").textContent=c&&c.extras?"Remove "+plural(c.extras,"file"):"Remove";
  $("c1").classList.toggle("done",!!s.card);
  $("c2").classList.toggle("done",!!c);
  $("c3").classList.toggle("done",!!c&&!c.moves&&!c.copies);
  $("c4").classList.toggle("done",!!c&&!c.extras);
  $("card-job").innerHTML=jobView("card");
  $("card-out").innerHTML=c?cardView(c):"";
  $("card-more").innerHTML=c?albumList("Not on the server or this PC",c.extraAlbums,"file")+albumList("Moving to",c.movedAlbums,"file"):"";
  pickView(c,!!running);

  // Server
  $("server-who").textContent=s.ssh||"The server";
  $("server-term").hidden=!(S.windows&&s.ssh&&job&&job.kind==="server"&&job.result&&job.result.needsWindow);
  $("server-job").innerHTML=job&&job.kind==="server"?serverView():"";

  // Settings
  for(const k of ["local","site","remote","ssh","card"]){const el=$("s-"+k);if(document.activeElement!==el)el.value=s[k]||""}
  $("tools-card").innerHTML=toolsView(t,s);
  $("log-path").textContent=s.log;
  $("install-job").innerHTML=jobView("install");
  document.querySelectorAll("pre").forEach(p=>p.scrollTop=p.scrollHeight);
}
let lastToast="";function toastOnce(m){if(m&&m!==lastToast){lastToast=m;toast(m,true)}}

function albumList(title,albums,unit){
  if(!albums.length)return "";
  const top=albums.slice(0,60);
  return `<div class="list"><h4>${esc(title)}</h4>${top.map(a=>`<div class="item"><span title="${esc(a.album)}">${esc(a.album)}</span><span>${plural(a.count,unit)}</span></div>`).join("")}
  ${albums.length>top.length?`<div class="more">and ${plural(albums.length-top.length,"more folder")}</div>`:""}</div>`;
}
// Lines of WinSCP's list that aren't in the numbers: shown, because one could be a file it deletes.
function unreadView(p){
  if(!p.lines.length)return "";
  const top=p.lines.slice(0,200);
  return `<div class="card"><h3>Lines this page couldn't read</h3><p>${p.removed?"The upload also does what these say, and that could be deleting a file. Only upload if they look right.":"They aren't in the numbers below. Nothing is deleted from the server."}</p>
  <pre>${top.map(esc).join("\n")}${p.lines.length>top.length?`\nand ${plural(p.lines.length-top.length,"more line")} (see Details)`:""}</pre></div>`;
}
function previewView(p){
  if(p.unread)return `<div class="card"><h3>WinSCP listed changes this page couldn't read</h3><p>Open Details above to see them. You can still upload: new and changed files are sent, and nothing is deleted from the server.</p></div>`;
  if(p.nothing)return `<div class="card"><div class="status done">Everything is already on the server (checked at ${esc(p.when)}).</div></div>`;
  return unreadView(p)+`<div class="tiles"><div class="tile"><b>${p.new.toLocaleString()}</b><span>new file${p.new===1?"":"s"}</span></div>
  <div class="tile"><b>${p.changed.toLocaleString()}</b><span>changed file${p.changed===1?"":"s"}</span></div>
  <div class="tile ${p.removed?"warn":""}"><b>${p.removed.toLocaleString()}</b><span>to remove from the server</span></div></div>
  ${p.removed?`<div class="card"><p>Removed: these are on the server but not on this PC (deleted or renamed here). They'll be deleted from the server.</p></div>`:""}
  ${albumList("New",p.newAlbums,"file")}${albumList("Changed",p.changedAlbums,"file")}${albumList("Removed from the server",p.removedAlbums,"file")}`;
}
const size=b=>b>=1e9?(b/1e9).toFixed(1)+" GB":Math.max(1,Math.round(b/1e6))+" MB";
function cardView(c){
  const tile=(n,text,warn)=>`<div class="tile ${warn&&n?"warn":""}"><b>${n.toLocaleString()}</b><span>${text}</span></div>`;
  const info=(title,text,more="")=>`<div class="card"><h3>${title}</h3><p>${text}</p>${more}</div>`;
  const newer=c.newer?info(plural(c.newer,"file")+" newer on the server","They're as big as this PC's, so they count as the same. That's normal if they were uploaded without keeping their dates. If you change tags on the server itself, copy those songs to this PC first."):"";
  const names=c.renamesLeft?info(plural(c.renamesLeft,"file")+" can't go on the card with "+(c.renamesLeft===1?"its":"their")+" own name","Memory cards don't allow some names that your server does. They can go on the card under a slightly different name; nothing is renamed on your server or this PC.",`<button class="btn alt small" style="margin-top:10px" onclick="showRenames()">See why, and add them</button>`):"";
  if(!c.moves&&!c.copies&&!c.extras&&!c.damaged){
    const left=c.left+c.renamesLeft;
    return `<div class="card"><div class="status done">${c.matches?`The card has the same music as your server: ${plural(c.songs,"song")}`:`Everything you chose is on the card. ${left?`${plural(left,"file")} from your server ${left===1?"isn't":"aren't"} ticked`:""}`} (checked at ${esc(c.when)}).</div></div>`+names+newer}
  return `<div class="tiles">${tile(c.moves,"to move to another folder")}${tile(c.copies,"to copy"+(c.copies?` (${size(c.bytes)})`:""))}${tile(c.extras,"not on the server or this PC",true)}</div>
  ${c.copies&&!c.fits?info("Not enough room on the card",`Copying needs about ${size(c.need)}, and ${size(c.free)} is free. ${c.moves?"Moving works without extra room. ":""}Untick some music below${c.extras?", or remove what's not on the server or this PC first and compare again":""}.`):""}
  ${c.damaged?info(plural(c.damaged,"damaged song"),"Not the same as on this PC when read to the end. Tick them below, and updating copies them again. If this keeps happening, the card may be wearing out."):""}
  ${c.downloads?info(plural(c.downloads,"file")+" will come from the server","This PC doesn't have the same copy. If you changed music here since your last upload, upload it first and compare again."):""}
  ${newer}${names}`;
}
// Choosing what goes on the card. The list is fetched once for each comparison; ticks are shown at once and sent in order.
const SIDES={server:"From the server",pc:"Only on this PC",renamed:"Needs another name"};
let picks=null, picksAsked=0, pickSide="server", pickOpen=new Set(), pickSent=Promise.resolve(), pickDrawn="";
async function loadPicks(id){picksAsked=id;const j=await api("/api/cardlist");
  if(!j)return;
  picks=j;pickDrawn="";pickOpen=new Set();
  picks.files.forEach((f,i)=>{const [artist,...rest]=f.folder.split("/");f.i=i;f.artist=artist||"(top folder)";f.album=rest.join(" / ")||"(no album folder)"});
  for(const side in SIDES){const all=pickTree(side,"");let n=0;all.forEach(a=>n+=a.albums.size);
    if(n<=25)all.forEach(a=>pickOpen.add(side+"/"+a.name));
    if(side==="renamed"&&n<=25)all.forEach(a=>a.albums.forEach((_,al)=>pickOpen.add(side+"/"+a.name+"/"+al)))}
  if(!picks.files.some(f=>f.side===pickSide))pickSide=(picks.files[0]||{side:"server"}).side;
  render()}
function pickTree(side,find){
  const artists=new Map();
  for(const f of picks.files){
    if(f.side!==side||find&&!(f.folder+"/"+f.name).toLowerCase().includes(find))continue;
    let a=artists.get(f.artist);if(!a)artists.set(f.artist,a={name:f.artist,files:[],albums:new Map()});
    a.files.push(f);if(!a.albums.has(f.album))a.albums.set(f.album,[]);a.albums.get(f.album).push(f)}
  return [...artists.values()].sort((a,b)=>a.name.localeCompare(b.name))}
let pickRows=[];
function pickView(c,running){
  const box=$("card-pick");
  if(c&&picksAsked!==c.id&&!running)loadPicks(c.id);
  if(!c||!c.toChoose||!picks||picks.id!==c.id){box.hidden=true;return}
  box.hidden=false;
  const find=$("pick-find").value.trim().toLowerCase();
  $("pick-sum").textContent=`${plural(c.copies,"file")} ticked${c.copies?` (${size(c.bytes)})`:""}, ${size(c.free)} free on the card. Your ticks are kept for next time.`;
  $("pick-about").textContent=pickSide==="server"?"On your server, but missing or different on the card. "+(c.all.server?"New music on your server gets ticked by itself.":"New music on your server stays unticked until you tick it, or press All."):
    pickSide==="pc"?"In this PC's music folder, but not on your server. They only go on the card, not to your server.":
    "Memory cards don't allow these names. Ticked files get the name shown here, only on the card.";
  $("pick-all").disabled=$("pick-none").disabled=running;
  const now=JSON.stringify([picks.id,pickSide,find,running,[...pickOpen],picks.files.map(f=>f.on?1:0).join("")]);
  if(now===pickDrawn)return;
  pickDrawn=now;
  const count={};for(const f of picks.files)count[f.side]=(count[f.side]||0)+1;
  $("pick-sides").innerHTML=Object.entries(SIDES).map(([k,t])=>`<button data-side="${k}" aria-pressed="${k===pickSide}">${t} · ${(count[k]||0).toLocaleString()}</button>`).join("");
  const list=$("pick-list"), top=list.scrollTop, focus=document.activeElement&&list.contains(document.activeElement)?document.activeElement.dataset.f:null;
  pickRows=[];
  const total=fs=>{const on=fs.filter(f=>f.on),b=fs.reduce((n,f)=>n+f.size,0);return `${on.length===fs.length||!on.length?plural(fs.length,"file"):`${on.length} of ${plural(fs.length,"file")}`} · ${size(b)}`};
  const row=(cls,files,key,name)=>{const n=pickRows.push({files,key})-1,on=files.filter(f=>f.on).length,open=!!find||pickOpen.has(key);
    return `<div class="p ${cls}"><input type="checkbox" data-n="${n}" data-f="c${esc(key)}" ${on===files.length?"checked":on?'data-some="1"':""} ${running?"disabled":""} aria-label="${esc(name)}"><button class="open" data-n="${n}" data-f="o${esc(key)}" aria-expanded="${open}"><svg viewBox="0 0 10 10" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 1l4 4-4 4"/></svg><span class="t" title="${esc(name)}">${esc(name)}</span></button><span class="n">${total(files)}</span></div>`};
  let html="";
  for(const a of pickTree(pickSide,find)){
    const k=pickSide+"/"+a.name;
    html+=row("p1",a.files,k,a.name);
    if(!find&&!pickOpen.has(k))continue;
    for(const [album,files] of a.albums){
      html+=row("p2",files,k+"/"+album,album);
      if(!find&&!pickOpen.has(k+"/"+album))continue;
      for(const f of files){const n=pickRows.push({files:[f],one:f})-1;
        html+=`<div class="p p3"><input type="checkbox" id="pf${n}" data-n="${n}" data-f="f${f.i}" ${f.on?"checked":""} ${running?"disabled":""}><label for="pf${n}">${esc(f.name)}${f.changed?"<small>Another version is on the card. This one replaces it.</small>":""}${f.why?`<small>On the card: ${esc(f.to)}</small>${f.why.map(w=>`<small>${esc(w)}</small>`).join("")}`:""}</label><span class="n">${size(f.size)}</span></div>`}
    }}
  list.innerHTML=html||`<div class="none">${find?"Nothing found here.":pickSide==="pc"?"Everything in this PC's music folder is on your server too, or already on the card.":pickSide==="renamed"?"Every name can go on the card as it is.":"Everything on your server is already on the card."}</div>`;
  list.querySelectorAll("[data-some]").forEach(x=>x.indeterminate=true);
  list.scrollTop=top;
  if(focus){const el=[...list.querySelectorAll("[data-f]")].find(x=>x.dataset.f===focus);if(el)el.focus()}
}
function sendPicks(body){const id=picks.id;
  pickSent=pickSent.then(async()=>{const j=await api("/api/cardchoice",{id,...body});
    if(j){if(S.card&&S.card.id===j.card.id)S.card=j.card;render()}
    else{picksAsked=0;await refresh()}})}  // it wasn't kept: show what is
function tick(files,on){files=files.filter(f=>f.on!==on);if(!files.length)return;
  files.forEach(f=>f.on=on);sendPicks({on,files:files.map(f=>f.i)});render()}
$("pick-list").onclick=e=>{const el=e.target.closest("[data-n]");if(!el)return;const r=pickRows[el.dataset.n];
  if(el.tagName==="BUTTON"){pickOpen.has(r.key)?pickOpen.delete(r.key):pickOpen.add(r.key);render();return}
  const on=!r.files.every(f=>f.on);let files=r.files;
  if(r.one){  // the covers and lyrics of an album go along with its songs
    const album=picks.files.filter(f=>f.side===r.one.side&&f.folder===r.one.folder);
    if(r.one.song&&album.some(f=>f.song&&f!==r.one&&f.on)===false)files=[r.one,...album.filter(f=>!f.song)]}
  tick(files,on)};
$("pick-sides").onclick=e=>{const b=e.target.closest("[data-side]");if(b){pickSide=b.dataset.side;$("pick-list").scrollTop=0;render()}};
$("pick-find").oninput=()=>render();
const pickEvery=on=>{const find=$("pick-find").value.trim().toLowerCase();
  if(find)return tick(pickTree(pickSide,find).flatMap(a=>a.files),on);
  picks.files.forEach(f=>{if(f.side===pickSide)f.on=on});sendPicks({side:pickSide,on});render()};
$("pick-all").onclick=()=>pickEvery(true);
$("pick-none").onclick=()=>pickEvery(false);
function showRenames(){pickSide="renamed";$("pick-find").value="";render();$("card-pick").scrollIntoView({behavior:"smooth",block:"start"})}
function serverView(){
  const run=job.state==="running";
  return `<div class="card"><div class="status ${run?"":job.state}">${run?'<div class="grow">Checking the server…</div><button class="btn alt small" onclick="api(\'/api/stop\')">Stop</button>':esc(job.message||"")}</div>
  ${run?'<div class="bar spin"><i></i></div>':""}<pre class="tall">${esc(lines.filter(l=>!l.startsWith("> ")).join("\n")||" ")}</pre></div>`;
}
function toolsView(t,s){
  const row=(ok,name,detail,extra="")=>`<div class="tool"><div class="mark ${ok?"yes":"no"}">${ok?"✓":"!"}</div><div class="grow"><b>${name}</b><small>${detail}</small></div>${extra}</div>`;
  return `<h3 style="margin-bottom:6px">Programs these use</h3>`+
   row(true,"Python "+esc(t.python),"Runs Music Tools.")+
   row(t.mutagen,"mutagen",t.mutagen?"Fixes tags (the Fix buttons).":"Needed by the tag Fix buttons.",t.mutagen?"":`<button class="btn small" onclick="api('/api/mutagen').then(refresh)">Install</button>`)+
   row(!!t.winscp,"WinSCP",t.winscp?esc(t.winscp):'Uploads the music. Free from <a href="https://winscp.net" target="_blank">winscp.net</a>; save your server as a site there.',`<button class="btn alt small" onclick="pickExe('winscp')">Choose…</button>`)+
   row(!!t.rsgain,"rsgain",t.rsgain?esc(t.rsgain):'Adds volume leveling tags. Free: the Windows zip from <a href="https://github.com/complexlogic/rsgain/releases" target="_blank">github.com/complexlogic/rsgain</a>; put rsgain.exe next to Music Tools, or choose it here.',`<button class="btn alt small" onclick="pickExe('rsgain')">Choose…</button>`)+
   row(!!t.ssh,"ssh",t.ssh?esc(t.ssh):"For the server check. Windows: Settings → System → Optional features → OpenSSH Client.")+
   (s.key&&!t.siteKey?row(true,"Server key",esc(s.key),`<button class="btn alt small" onclick="pickExe('key')">Choose…</button>`):"");
}

// actions
$("check-go").onclick=async()=>{if(await api("/api/check")){S.checked=false;render();refresh()}};
$("tags").onchange=e=>saveSettings({replaygain:e.target.checked});
$("preview-go").onclick=async()=>{if(await api("/api/preview",{tags:$("tags").checked})){lines=[];refresh()}};
$("upload-go").onclick=async()=>{const p=S.preview;
  if(p&&p.removed&&!confirm(`Upload ${plural(p.new+p.changed,"file")} and delete ${plural(p.removed,"file")} from the server?`))return;
  if(await api("/api/upload")){lines=[];refresh()}};
$("card-go").onclick=async()=>{if(await api("/api/card",{full:$("card-full").checked})){lines=[];refresh()}};
$("card-update").onclick=async()=>{await pickSent;if(await api("/api/cardupdate")){lines=[];refresh()}};
$("card-remove").onclick=async()=>{const c=S.card;
  if(!confirm(`Delete ${plural(c.extras,"file")} from the card? They aren't on your server or this PC.`+(c.extraSongs*4>c.cardSongs?`\n\nThat's ${c.extraSongs.toLocaleString()} of the ${plural(c.cardSongs,"song")} on the card. Look through the list first.`:"")))return;
  if(await api("/api/cardremove")){lines=[];refresh()}};
$("card-log").onclick=e=>{e.preventDefault();api("/api/cardlog")};
async function checkServer(){show("server");if(await api("/api/server")){lines=[];refresh()}}
$("server-go").onclick=checkServer;
$("show-log").onclick=()=>api("/api/showlog");
$("server-term").onclick=()=>api("/api/terminal");
$("shortcut").onclick=async()=>{const j=await api("/api/shortcut");if(j)toast(j.message)};
let saveTimer;
for(const k of ["local","site","remote","ssh","card"])$("s-"+k).oninput=()=>{clearTimeout(saveTimer);saveTimer=setTimeout(()=>saveSettings({[k]:$("s-"+k).value}),400)};
async function saveSettings(part){const j=await api("/api/settings",{settings:part});if(j){S={...S,...j};render();$("saved-note").textContent="Saved."}}
document.querySelectorAll("[data-pick]").forEach(b=>b.onclick=async()=>{const k=b.dataset.pick;
  const j=await api("/api/pick",{kind:"folder",start:S.settings[k]});if(j&&j.path){$("s-"+k).value=j.path;saveSettings({[k]:j.path})}});
async function unlockKey(){
  let j=await api("/api/unlock");if(!j)return;
  if(!j.opened){
    toast("Choose your key: the .ppk file your WinSCP site uses.");
    const f=await api("/api/pick",{kind:"key",start:""});if(!f||!f.path)return;
    await saveSettings({key:f.path});
    j=await api("/api/unlock");if(!j)return;
    if(!j.opened){toast("That file isn't there anymore. Choose it again.",true);return}
  }
  toast("Type the passphrase in Pageant's window, then try again here. If you don't see it, look in the taskbar.",false,9000)}
async function pickExe(k){const j=await api("/api/pick",{kind:k==="key"?"key":"file",start:k==="key"?"":S.settings[k]});if(j&&j.path)saveSettings({[k]:j.path})}

// keep the server going while this window is open; tell it when it closes
setInterval(()=>api("/api/ping"),20000);
window.addEventListener("pagehide",()=>navigator.sendBeacon("/api/bye",JSON.stringify({token:TOKEN})));
document.addEventListener("visibilitychange",()=>{if(!document.hidden)refresh()});
show(page);refresh().then(()=>{if(S&&!S.settings.local)show("settings")});
</script></body></html>
"""

if __name__ == "__main__":
    try:
        sys.exit(main())
    except SystemExit:
        raise
    except BaseException:  # noqa: BLE001 - with no console, say what happened in a box
        fatal("Music Tools couldn't start:\n\n" + traceback.format_exc())
        sys.exit(1)
