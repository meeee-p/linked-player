"""
Music Tools: one window for getting music from this PC onto the server.

  Check & fix   the music check (names, covers, tags) with its Rename / Fix buttons
  Upload        adds volume leveling tags (rsgain), shows what would change, then uploads (WinSCP)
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
import urllib.request
import webbrowser
from collections import deque

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import check_music_names as cm  # noqa: E402
import music_fix  # noqa: E402

WINDOWS = os.name == "nt"
NO_WINDOW = 0x08000000 if WINDOWS else 0  # CREATE_NO_WINDOW: no console flashing up
DATA_DIR = (os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "Linked Player", "Music Tools")
            if WINDOWS else os.path.join(os.path.expanduser("~"), ".config", "linked-player", "music-tools"))
SETTINGS_FILE = os.path.join(DATA_DIR, "settings.json")
INSTANCE_FILE = os.path.join(DATA_DIR, "running.json")
ERROR_LOG = os.path.join(DATA_DIR, "errors.txt")
FILEMASK = "|desktop.ini; Thumbs.db; *.tmp; .*"
QUIET_EXIT_S = 180  # no sign of the window for this long: stop (hidden windows check in rarely)

DEFAULTS = {
    "local": "",            # the Lossless folder on this PC
    "site": "Music server",  # the WinSCP site
    "remote": "",           # the Lossless folder on the server
    "ssh": "",              # user@server, for the server check
    "replaygain": True,     # add volume leveling tags before uploading
    "winscp": "",           # WinSCP.com, if not in the usual places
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


def winscp_script(s, preview, delete=True):
    """A WinSCP script file (quotes in its own syntax, so nothing goes through the command line).
    Without [delete], songs that are only on the server stay there."""
    q = lambda text: '"' + text.replace('"', '""') + '"'  # noqa: E731
    lines = [
        "option batch abort",
        "option confirm off",
        "open " + q(s["site"]),
        "synchronize remote" + (" -delete" if delete else "") + " -criteria=time,size -filemask=" + q(FILEMASK)
        + (" -preview" if preview else "") + " " + q(s["local"]) + " " + q(s["remote"]),
        "exit",
    ]
    fd, path = tempfile.mkstemp(prefix="music-tools-", suffix=".txt")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write("\r\n".join(lines) + "\r\n")
    return path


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
        self.progress = None  # [done, of]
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

    def run(self, args, on_line=None):
        """Runs a program, its output into the log. Returns its exit code (None if it couldn't start)."""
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


class Tools:
    def __init__(self):
        self.settings = load_settings()
        self.job = None
        self.library = None  # music_fix.Library after a check
        self.library_lock = threading.Lock()
        self.check_gen = 0  # goes up with each finished check, so the page reloads the report
        self.check_summary = ""
        self.preview = None  # the last upload preview, with the settings it was made with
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
            },
            "localOk": bool(s["local"]) and os.path.isdir(s["local"]),
            "checked": self.library is not None,
            "checkGen": self.check_gen,
            "checkSummary": self.check_summary,
            "preview": self.preview,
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
                 "remote": "the music folder on the server", "ssh": "the server login (user@server)"}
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

    def start_install_mutagen(self):
        def work(job):
            code = job.run([python_exe(), "-m", "pip", "install", "--user", "mutagen"])
            if code != 0:
                raise music_fix.FixError("Couldn't install mutagen (see Details).")
            job.message = "Installed. Close Music Tools and open it again to use it."
        return self.start("install", "Installing mutagen", work)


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
            "p=f.askdirectory(initialdir=s or None,title='Choose a folder') if k=='folder' else "
            "f.askopenfilename(initialdir=s or None,title='Choose the program',filetypes=[('Programs','*.exe *.com'),('All files','*.*')])\n"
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
            data = body.encode("utf-8")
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
                save_settings(tools.settings)
                return dict(ok, **tools.status())
            if path == "/api/pick":
                start = str(req.get("start") or "")
                return dict(ok, path=pick("folder" if req.get("kind") == "folder" else "file", start))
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
.note{font-size:13px;color:var(--mut);margin-top:10px}
</style></head><body>
<nav>
  <h1>MUSIC TOOLS</h1>
  <button data-page="check"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 11l3 3 8-8"/><path d="M20 12v6a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h9"/></svg>Check &amp; fix<i class="dot"></i></button>
  <button data-page="upload"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M16 16l-4-4-4 4"/><path d="M12 12v9"/><path d="M20.4 18.4A5 5 0 0 0 18 9h-1.3A8 8 0 1 0 3 16.3"/></svg>Upload<i class="dot"></i></button>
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
function toast(text,bad){const t=$("toast");t.textContent=text;t.className="toast show"+(bad?" bad":"");
  clearTimeout(toastTimer);toastTimer=setTimeout(()=>t.className="toast"+(bad?" bad":""),bad?6000:3000)}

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
  const count=run&&p?(p[1]>0?`${p[0].toLocaleString()} of ${p[1].toLocaleString()}`:(job.kind==="preview"?plural(p[0],"album")+" tagged so far":"")):"";
  const msg=run?esc(job.title)+"…":esc(job.message||(job.state==="done"?"Done.":job.state==="stopped"?"Stopped.":"It didn't work."));
  return `<div class="card"><div class="status ${run?"":job.state}"><div class="grow">${msg}${count?` <span style="color:var(--mut)">· ${count}</span>`:""}</div>
  ${run?`<button class="btn alt small" onclick="api('/api/stop')">Stop</button>`:""}
  ${!run&&job.kind==="upload"&&job.state==="done"&&S.settings.ssh?`<button class="btn alt small" onclick="checkServer()">Check the server now</button>`:""}</div>${bar}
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

  // Server
  $("server-who").textContent=s.ssh||"The server";
  $("server-term").hidden=!(S.windows&&s.ssh&&job&&job.kind==="server"&&job.result&&job.result.needsWindow);
  $("server-job").innerHTML=job&&job.kind==="server"?serverView():"";

  // Settings
  for(const k of ["local","site","remote","ssh"]){const el=$("s-"+k);if(document.activeElement!==el)el.value=s[k]||""}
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
   row(!!t.ssh,"ssh",t.ssh?esc(t.ssh):"For the server check. Windows: Settings → System → Optional features → OpenSSH Client.");
}

// actions
$("check-go").onclick=async()=>{if(await api("/api/check")){S.checked=false;render();refresh()}};
$("tags").onchange=e=>saveSettings({replaygain:e.target.checked});
$("preview-go").onclick=async()=>{if(await api("/api/preview",{tags:$("tags").checked})){lines=[];refresh()}};
$("upload-go").onclick=async()=>{const p=S.preview;
  if(p&&p.removed&&!confirm(`Upload ${plural(p.new+p.changed,"file")} and delete ${plural(p.removed,"file")} from the server?`))return;
  if(await api("/api/upload")){lines=[];refresh()}};
async function checkServer(){show("server");if(await api("/api/server")){lines=[];refresh()}}
$("server-go").onclick=checkServer;
$("show-log").onclick=()=>api("/api/showlog");
$("server-term").onclick=()=>api("/api/terminal");
$("shortcut").onclick=async()=>{const j=await api("/api/shortcut");if(j)toast(j.message)};
let saveTimer;
for(const k of ["local","site","remote","ssh"])$("s-"+k).oninput=()=>{clearTimeout(saveTimer);saveTimer=setTimeout(()=>saveSettings({[k]:$("s-"+k).value}),400)};
async function saveSettings(part){const j=await api("/api/settings",{settings:part});if(j){S={...S,...j};render();$("saved-note").textContent="Saved."}}
document.querySelectorAll("[data-pick]").forEach(b=>b.onclick=async()=>{const k=b.dataset.pick;
  const j=await api("/api/pick",{kind:"folder",start:S.settings[k]});if(j&&j.path){$("s-"+k).value=j.path;saveSettings({[k]:j.path})}});
async function pickExe(k){const j=await api("/api/pick",{kind:"file",start:S.settings[k]});if(j&&j.path)saveSettings({[k]:j.path})}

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
