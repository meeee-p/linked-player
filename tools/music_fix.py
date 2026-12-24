"""
The fixes behind the Rename and Fix buttons of check_music_names.py --serve, and the small web
server that runs them. Only this PC can reach it (it listens on 127.0.0.1), every request needs the
key that's in the page, and a fix is only done when the check still finds that problem: the page
says which problem and file, this works out the new name or tag itself.

Renames stay in the album's folder (or rename the album folder itself), never overwrite another
file, and are undone if any rename in a batch fails. Tags are written with mutagen (pip install
mutagen). Every change can be undone while the check runs, and is written to a log file.
"""
import http.server
import json
import os
import re
import secrets
import threading
import time
import webbrowser

import check_music_names as cm

RENAMES = (cm.P_NAME, cm.P_DIGITS, cm.P_DISC_ON_SINGLE, cm.P_DISC_MISSING)
FILE_TAGS = (cm.P_TAG_TRACK, cm.P_TAG_DISC, cm.P_TAG_TITLE, cm.P_TAG_MISSING)
ALBUM_TAGS = (cm.P_TAG_ARTIST, cm.P_TAG_ALBUM, cm.P_TAG_YEAR)


class FixError(Exception):
    """A fix that can't be done, with the reason in plain words."""


# ---------- names ----------

def album_name_parts(album_folder):
    """("1997", "OK Computer") from "1997 - OK Computer", or (None, the folder name)."""
    m = cm.ALBUM.match(album_folder)
    return (m.group(1), m.group(2)) if m else (None, album_folder)


# ---------- tags ----------

def _mutagen():
    try:
        import mutagen  # noqa: F401
        from mutagen import File
        return File
    except ImportError:
        raise FixError("Fixing tags needs the free mutagen package. Close the check's window and run "
                       "“Check music on this PC” again: it installs it. (Or run: pip install mutagen)")


def open_tags(path):
    f = _mutagen()(path, easy=True)
    if f is None:
        raise FixError(f"Can't write tags to {os.path.basename(path)} (this kind of file isn't supported).")
    if f.tags is None:
        f.add_tags()
    return f


def set_tags(path, values):
    """Writes {key: value or None} (mutagen easy keys: title, album, albumartist, artist, tracknumber,
    discnumber, date). Returns the old values for undo: {key: [values] or None}."""
    f = open_tags(path)
    old = {}
    for key, value in values.items():
        old[key] = list(f[key]) if key in f else None
        if value is None:
            if key in f:
                del f[key]
        else:
            f[key] = value if isinstance(value, list) else [value]
    try:
        f.save()
    except Exception as e:  # noqa: BLE001 - mutagen raises several kinds
        raise FixError(f"Couldn't save the tags of {os.path.basename(path)}: {e}")
    return old


def number_keeping_total(old, n):
    """'3/12' with n=4 -> '4/12'; '3' -> '4'."""
    if old and "/" in old:
        return f"{n}/{old.split('/', 1)[1]}"
    return str(n)


# ---------- the check, for one folder ----------

class Library:
    """The checked library and what the page shows, kept up to date as things are fixed."""

    def __init__(self, root, art=True, tags=True, log_path=None, progress=None):
        self.root = os.path.abspath(root)
        self.lib = cm.library_root(self.root)
        self.art, self.tags = art, tags
        self.log_path = log_path
        self.undo = []  # [(description, [ops], [folders touched])]
        self.lock = threading.Lock()
        self.full_check(progress)

    def full_check(self, progress=None):
        problems, suggestions, self.files, self.folders = cm.check(self.root, art=self.art, tags=self.tags, progress=progress)
        self.entries = {f: cm.folder_entry(self.root, self.lib, f, problems[f], suggestions.get(f, ""))
                        for f in sorted(problems, key=str.lower)}

    def data(self):
        return cm.report_data(self.root, list(self.entries.values()), self.files, self.folders,
                              live=True, undo=self.undo[-1][0] if self.undo else None)

    def files_in(self, folder):
        path = os.path.join(self.root, folder)
        try:
            names = sorted(os.listdir(path))
        except OSError:
            return []
        return [n for n in names if os.path.splitext(n)[1].lower() in cm.AUDIO and not n.startswith(".")
                and os.path.isfile(os.path.join(path, n))]

    def recheck(self, folder):
        """Checks one folder again; returns the page's update for it."""
        files = self.files_in(folder)
        found, suggestion = cm.check_folder(self.root, self.lib, folder, files, self.art, self.tags) if files else ({}, "")
        entry = cm.folder_entry(self.root, self.lib, folder, found, suggestion) if found else None
        if entry:
            self.entries[folder] = entry
        else:
            self.entries.pop(folder, None)
        return entry

    def current(self, folder):
        """(problems {problem: [(file, suggestion)]}, suggested folder name) as the check finds them now."""
        if folder not in self.entries:
            raise FixError("That album has no problems any more. Use Check again to refresh the page.")
        files = self.files_in(folder)
        if not files:
            raise FixError("That folder has no music files any more. Use Check again to refresh the page.")
        return cm.check_folder(self.root, self.lib, folder, files, self.art, self.tags)

    # ---------- fixes ----------

    def fix(self, req):
        with self.lock:
            folder = req.get("folder", "").replace("/", os.sep)
            action, problem, file = req.get("action"), req.get("problem"), req.get("file")
            found, suggestion = self.current(folder)
            parts = cm.album_parts(self.root, self.lib, folder) or []
            if len(parts) != 2:
                raise FixError("Only files inside an Artist\\Album folder can be fixed here.")
            ops, touched, what = [], [folder], ""
            if action == "rename-folder":
                if not suggestion:
                    raise FixError("There's no suggested name for this folder any more.")
                new = self.rename_folder(folder, suggestion, ops)
                touched, what = [folder, new], f"Renamed the folder to “{suggestion}”"
            elif action == "rename":
                items = self.items(found, problem, file, RENAMES)
                pairs = [(f, s + os.path.splitext(f)[1]) for f, s in items if s and not s.startswith(("same number", "tag: ", "art: "))]
                if not pairs:
                    raise FixError("There's no suggested name for that file.")
                self.rename_files(folder, pairs, ops)
                what = f"Renamed {cm.plural(len(pairs), 'file')}"
            elif action == "tag-name":
                if problem in ALBUM_TAGS:
                    self.album_tags_from_folder(folder, parts, problem, ops)
                    what = {cm.P_TAG_ARTIST: "Set the album artist tags", cm.P_TAG_ALBUM: "Set the album tags",
                            cm.P_TAG_YEAR: "Set the year tags"}[problem]
                else:
                    items = self.items(found, problem, file, FILE_TAGS)
                    for f, _ in items:
                        self.file_tags_from_name(folder, parts, f, problem, ops)
                    what = f"Fixed the tags of {cm.plural(len(items), 'file')}"
            elif action == "name-tag":
                if problem == cm.P_TAG_TITLE:
                    items = self.items(found, problem, file, (cm.P_TAG_TITLE,))
                    pairs = []
                    for f, s in items:
                        m = cm.TRACK.match(os.path.splitext(f)[0])
                        title = cm.safe_name(s[len("tag: "):]) if s.startswith("tag: ") else ""
                        if m and title:
                            stem = (f"{m.group(1)}-" if m.group(1) else "") + f"{m.group(2)} - {title}"
                            pairs.append((f, stem + os.path.splitext(f)[1]))
                    if not pairs:
                        raise FixError("There's no title in the tags to use.")
                    self.rename_files(folder, pairs, ops)
                    what = f"Renamed {cm.plural(len(pairs), 'file')} to their title tags"
                elif problem in (cm.P_TAG_ALBUM, cm.P_TAG_YEAR):
                    target = self.folder_from_tags(found, parts, problem)
                    new = self.rename_folder(folder, target, ops)
                    touched, what = [folder, new], f"Renamed the folder to “{target}”"
                else:
                    raise FixError("That can't be fixed from the tags.")
            else:
                raise FixError("Unknown fix.")
            self.undo.append((what, ops, touched))
            self.log(what, ops)
            return self.updates(touched, what)

    def undo_last(self):
        with self.lock:
            if not self.undo:
                raise FixError("Nothing to undo.")
            what, ops, touched = self.undo.pop()
            for n, op in enumerate(reversed(ops)):
                try:
                    if op[0] == "rename":
                        os.rename(op[2], op[1])
                    else:
                        set_tags(op[1], op[2])
                except (OSError, FixError) as e:
                    left = ops[:len(ops) - n]
                    self.undo.append((what, left, touched))  # what's left can be tried again
                    raise FixError(f"Couldn't undo all of it ({e}). If a player has the files open, close it and try Undo again.")
            self.log(f"Undid: {what}", [])
            return self.updates(list(reversed(touched)), f"Undid: {what}")

    def updates(self, touched, message):
        out = []
        for i, folder in enumerate(touched):
            entry = self.recheck(folder) if os.path.isdir(os.path.join(self.root, folder)) else None
            if entry is None:
                self.entries.pop(folder, None)
            out.append({"key": folder.replace(os.sep, "/"), "entry": entry})
        return {"ok": True, "message": message, "updates": out,
                "undo": self.undo[-1][0] if self.undo else None}

    @staticmethod
    def items(found, problem, file, allowed):
        if problem not in allowed or problem not in found:
            raise FixError("That problem isn't there any more. Use Check again to refresh the page.")
        items = found[problem]
        if file is not None:
            items = [(f, s) for f, s in items if f == file]
            if not items:
                raise FixError(f"{file} doesn't have that problem any more.")
        return items

    def rename_files(self, folder, pairs, ops):
        """Renames files inside one folder: [(old name, new name)]. Checks clashes first; on a failure,
        undoes the renames already done."""
        path = os.path.join(self.root, folder)
        existing = {n.lower() for n in os.listdir(path)}
        sources = {old.lower() for old, _ in pairs}
        finals = [new.lower() for _, new in pairs]
        for old, new in pairs:
            if os.sep in new or "/" in new or new in (".", ".."):
                raise FixError(f"“{new}” isn't a file name.")
        if len(set(finals)) != len(finals):
            raise FixError("Two files would get the same name. Fix the track numbers first.")
        for (old, new) in pairs:
            if new.lower() in existing and new.lower() not in sources:
                raise FixError(f"There's already a file called “{new}” in that folder.")
        done = []
        try:
            # Through temporary names, so swaps (01 <-> 02) and case-only changes work.
            temps = []
            for old, new in pairs:
                tmp = os.path.join(path, f".musicfix-{secrets.token_hex(4)}-{old}")
                os.rename(os.path.join(path, old), tmp)
                done.append((os.path.join(path, old), tmp))
                temps.append((tmp, os.path.join(path, new)))
            for tmp, final in temps:
                os.rename(tmp, final)
                done.append((tmp, final))
        except OSError as e:
            for src, dst in reversed(done):
                try:
                    os.rename(dst, src)
                except OSError:
                    pass
            raise FixError(f"Couldn't rename the files ({e.strerror or e}). If a player has them open, close it and try again.")
        for old, new in pairs:
            ops.append(("rename", os.path.join(path, old), os.path.join(path, new)))

    def rename_folder(self, folder, new_name, ops):
        if not new_name or os.sep in new_name or "/" in new_name:
            raise FixError(f"“{new_name}” isn't a folder name.")
        src = os.path.join(self.root, folder)
        dst = os.path.join(os.path.dirname(src), new_name)
        if os.path.exists(dst) and os.path.normcase(os.path.abspath(dst)) != os.path.normcase(os.path.abspath(src)) \
                and os.path.basename(dst).lower() != os.path.basename(src).lower():
            raise FixError(f"There's already a folder called “{new_name}” next to it. Move the files across by hand.")
        try:
            if os.path.basename(dst).lower() == os.path.basename(src).lower():  # case-only change
                tmp = src + f".musicfix-{secrets.token_hex(4)}"
                os.rename(src, tmp)
                try:
                    os.rename(tmp, dst)
                except OSError:
                    os.rename(tmp, src)  # back to its own name, not the made-up one
                    raise
            else:
                os.rename(src, dst)
        except OSError as e:
            raise FixError(f"Couldn't rename the folder ({e.strerror or e}). If Explorer or a player has it open, close it and try again.")
        ops.append(("rename", src, dst))
        return os.path.relpath(dst, self.root)

    def file_tags_from_name(self, folder, parts, f, problem, ops):
        path = os.path.join(self.root, folder, f)
        m = cm.TRACK.match(os.path.splitext(f)[0])
        tags = open_tags(path)
        values = {}
        if problem == cm.P_TAG_TRACK and m:
            values["tracknumber"] = number_keeping_total(tags.get("tracknumber", [""])[0], int(m.group(2)))
        elif problem == cm.P_TAG_DISC and m and m.group(1):
            values["discnumber"] = number_keeping_total(tags.get("discnumber", [""])[0], int(m.group(1)))
        elif problem == cm.P_TAG_TITLE and m:
            values["title"] = m.group(3)
        elif problem == cm.P_TAG_MISSING:
            year, album = album_name_parts(parts[1])
            if not tags.get("title") and m:
                values["title"] = m.group(3)
            if not tags.get("album"):
                values["album"] = album
            if not tags.get("artist"):
                values["artist"] = parts[0]
            if not tags.get("albumartist"):
                values["albumartist"] = parts[0]
            if not tags.get("tracknumber") and m:
                values["tracknumber"] = str(int(m.group(2)))
            if not tags.get("date") and year:
                values["date"] = year
        if not values:
            raise FixError(f"Nothing to fill in for {f} from its name.")
        ops.append(("tags", path, set_tags(path, values)))

    def album_tags_from_folder(self, folder, parts, problem, ops):
        year, album = album_name_parts(parts[1])
        key, value = {cm.P_TAG_ARTIST: ("albumartist", parts[0]), cm.P_TAG_ALBUM: ("album", album),
                      cm.P_TAG_YEAR: ("date", year)}[problem]
        if not value:
            raise FixError("The folder name doesn't say what to use.")
        for f in self.files_in(folder):
            path = os.path.join(self.root, folder, f)
            try:
                ops.append(("tags", path, set_tags(path, {key: value})))
            except FixError:
                for op in reversed(ops):  # put back the files already changed
                    if op[0] == "tags":
                        set_tags(op[1], op[2])
                ops.clear()
                raise

    @staticmethod
    def folder_from_tags(found, parts, problem):
        year, album = album_name_parts(parts[1])
        hint = next((s for _, s in found.get(problem, []) if s.startswith("tag: ")), "")[len("tag: "):]
        if not year or not hint:
            raise FixError("The tags don't say what to use.")
        if problem == cm.P_TAG_ALBUM:
            album = cm.safe_name(hint)
        else:
            year = cm.year_of(hint) or year
        return f"{year} - {album}"

    def log(self, what, ops):
        if not self.log_path:
            return
        lines = [f"{time.strftime('%Y-%m-%d %H:%M:%S')}  {what}"]
        for op in ops:
            if op[0] == "rename":
                lines.append(f"    {op[1]}  ->  {os.path.basename(op[2])}")
            else:
                lines.append(f"    tags of {op[1]} (before: " + ", ".join(
                    f"{k}={'/'.join(v) if v else '(none)'}" for k, v in op[2].items()) + ")")
        try:
            os.makedirs(os.path.dirname(os.path.abspath(self.log_path)), exist_ok=True)
            with open(self.log_path, "a", encoding="utf-8") as out:
                out.write("\n".join(lines) + "\n")
        except OSError:
            pass


# ---------- the web server ----------

def serve(library, open_browser=True, port=0):
    """Serves the page and its buttons on 127.0.0.1 until the window is closed (Ctrl+C)."""
    token = secrets.token_urlsafe(24)

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _host_ok(self):
            host = (self.headers.get("Host") or "").split(":")[0]
            return host in ("127.0.0.1", "localhost")

        def _send(self, code, body, kind="application/json"):
            data = body.encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", kind + "; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if not self._host_ok() or self.path.split("?")[0] != "/":
                return self._send(404, "Not found", "text/plain")
            with library.lock:
                data = library.data()
            data["token"] = token
            self._send(200, cm.render_html(data), "text/html")

        def do_POST(self):
            if not self._host_ok():
                return self._send(403, "{}")
            try:
                length = min(int(self.headers.get("Content-Length") or 0), 1 << 20)
                req = json.loads(self.rfile.read(length) or b"{}")
            except ValueError:
                return self._send(400, json.dumps({"ok": False, "message": "Bad request."}))
            if not secrets.compare_digest(str(req.get("token", "")), token):
                return self._send(403, json.dumps({"ok": False, "message": "This page is from an earlier check. Reload it."}))
            try:
                if self.path == "/api/fix":
                    out = library.fix(req)
                elif self.path == "/api/undo":
                    out = library.undo_last()
                elif self.path == "/api/recheck":
                    with library.lock:
                        library.full_check()
                        out = {"ok": True, "data": library.data()}
                else:
                    return self._send(404, "{}")
            except FixError as e:
                out = {"ok": False, "message": str(e)}
            except Exception as e:  # noqa: BLE001 - tell the page instead of dropping the connection
                out = {"ok": False, "message": f"Something went wrong: {e}"}
            self._send(200, json.dumps(out, ensure_ascii=False))

    server = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
    url = f"http://127.0.0.1:{server.server_address[1]}/"
    print(f"\nThe report is open in your browser ({url}).")
    print("Leave this window open while you fix things there; close it when you're done.")
    if library.log_path:
        print(f"Every change is written to {library.log_path}")
    if open_browser:
        webbrowser.open(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
