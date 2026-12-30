"""
The SD card page's logic (Music Tools, music_tools.py): makes a music player's card hold the same
files as the server, in the same folders, or the part of them (and of this PC's own music) that was ticked.

  read_listing   what the server has (the output of list_command, run there through WinSCP)
  scan           what a folder has (the card, or this PC's music)
  card_names     what each file is called on the card (some names aren't possible there), and why
  make_plan      what to move, copy and remove
  move_files / copy_file / remove_files   do it

A song that's already on the card in another folder is moved, not copied again. It's recognised by
its contents: a FLAC file holds a fingerprint of its sound, which stays the same when tags change.
Files are named by their path inside the music folder, always with "/".
"""
import base64
import gzip
import hashlib
import os
import re
import secrets
import shutil
import unicodedata
from collections import defaultdict

import check_music_names as cm
from music_fix import FixError

BESIDE = {".jpg", ".jpeg", ".png", ".lrc", ".cue"}  # covers and lyrics go along with the songs
JUNK = {"desktop.ini", "thumbs.db", ".ds_store"}  # may go when they're all that's left in a folder
SKIP_DIRS = {"system volume information", "$recycle.bin", "lost.dir"}
TEMP_DIR = ".music-tools-temp"  # on the card: files that are still being copied
SAME_TIME_S = 2  # FAT cards keep times in steps of 2 seconds
CLUSTER = 128 << 10  # a file takes up whole blocks of the card, up to this big
CHUNK = 1 << 20
START, END = "MUSIC-LIST-START", "MUSIC-LIST-END"


class Stopped(Exception):
    """Someone pressed Stop."""


def is_song(rel):
    return os.path.splitext(rel)[1].lower() in cm.AUDIO


def wanted(rel):
    parts = rel.split("/")
    return (not any(p.startswith(".") or p.lower() in SKIP_DIRS for p in parts)
            and (is_song(rel) or os.path.splitext(rel)[1].lower() in BESIDE))


def key(rel):
    """Two names a card can't tell apart (or that only look the same) have the same key."""
    return unicodedata.normalize("NFC", rel).lower()


# ---------- names a card can hold ----------

FORBIDDEN = '<>:"|?*\\'
SURROGATE = re.compile("[\udc80-\udcff]")  # a byte that isn't Unicode, the way Python keeps it


def readable(text):
    """For showing: letters that couldn't be read become a question mark in a diamond."""
    return SURROGATE.sub("\ufffd", text)


def name_problems(rel):
    """Why Windows and memory cards refuse this path, one sentence for each thing that's wrong with it.
    Linux allows nearly anything, so the server can have such files."""
    why, parts = [], rel.split("/")
    for i, part in enumerate(parts):
        what = f"The folder “{readable(part)}”" if i < len(parts) - 1 else "The file's name"
        bad = [c for c in FORBIDDEN if c in part]
        if bad:
            why.append(f"{what} has {' and '.join(bad)} in it. Memory cards don't allow "
                       f"{'that character' if len(bad) == 1 else 'those characters'} in names.")
        if re.search(r"[\x00-\x1f]", part):
            why.append(f"{what} has an invisible character in it, like a tab or a new line. Memory cards don't allow those.")
        if SURROGATE.search(part):
            why.append(f"{what} has letters saved in an old way that can't be read any more.")
        if part != part.rstrip(". "):
            why.append(f"{what} ends with a {'dot' if part.endswith('.') else 'space'}. Windows can't use names that do.")
    return why


def _allowed(part, is_file):
    """The nearest name a card can hold: "Re: Stacks" -> "Re - Stacks"."""
    stem, ext = os.path.splitext(part) if is_file else (part, "")
    # Names that aren't Unicode are nearly always the old Western letters.
    stem = SURROGATE.sub(lambda m: chr(ord(m.group()) - 0xdc00) if ord(m.group()) >= 0xdca0 else "_", stem)
    stem = cm.safe_name(stem) or "_"
    return ("_" + stem if stem.startswith(".") else stem) + ext


def card_names(files, given=None, taken=None, folders=None):
    """What [files] are called on the card: {name there: (path, [why it isn't the same])}. A name that's
    fine stays as it is; when two are the same to a card, the first one keeps it.
    [given]: {path: name} of names that were given out before. They stay, or a new file on the server could
    get the name, and so the place, of one that's already on the card.
    [taken] and [folders]: the names and folders in use, for a second list on the same card."""
    out, given = {}, given or {}
    taken = {} if taken is None else taken  # {key of a name: whose it is}
    folders = {} if folders is None else folders
    good, odd = [], []
    for f in files:
        why = name_problems(f)
        (odd if why else good).append((f, why))
    odd.sort(key=lambda x: x[0] not in given)
    for f, why in good + odd:
        parts = f.split("/")
        if why:
            parts = [_allowed(p, i == len(parts) - 1) if name_problems(p) else p for i, p in enumerate(parts)]
        # Folders that are the same to a card are one folder there, written like the first of them.
        folder = ""
        for p in parts[:-1]:
            folder = folders.setdefault(key(folder + p), folder + p + "/")
        name = folder + parts[-1]
        other = taken.get(key(name))
        if other is not None and not why:
            a, b = (unicodedata.normalize("NFC", x) for x in (f, other))
            why = [f"“{readable(other)}” gets this name on the card." if key(f) != key(other) else
                   ("Its accents are written in another way than in" if a == b else "Only capitals differ from")
                   + f" “{readable(other)}”, and a memory card takes those for the same name."]
        before = given.get(f, "")
        if why and before.startswith(folder) and "/" not in before[len(folder):] and key(before) not in taken:
            name = before
        elif other is not None:
            stem, ext = os.path.splitext(name)
            n = 2
            while key(f"{stem} ({n}){ext}") in taken:
                n += 1
            name = f"{stem} ({n}){ext}"
        taken[key(name)] = f
        out[name] = (f, why)
    return out


def full(root, rel):
    """The path for Windows' own calls: \\\\?\\ allows more than 260 characters."""
    path = os.path.join(os.path.abspath(root), *rel.split("/")) if rel else os.path.abspath(root)
    return "\\\\?\\" + path if os.name == "nt" and not path.startswith("\\\\") else path


# ---------- what's there ----------

def list_command(remote):
    """The command that lists the server's music folder. The names come back packed as plain letters,
    so nothing on the way (WinSCP, Windows' console) can garble them. The last entry says whether it
    all worked."""
    folder = "'" + remote.replace("'", "'\\''") + "'"
    find = r"cd -- %s && find -L . -type f -printf '%%s\t%%T@\t%%P\0'" % folder
    script = f"echo {START}; {{ ( {find} ) 2>&1; printf '\\0END\\t%s\\0' $?; }} | gzip -c | base64; echo {END}"
    return _packed(script.encode())


def _packed(script):
    """A shell script as one command. WinSCP and the server's shell would each read quotes and % in their
    own way, so it goes as plain letters."""
    return "echo " + base64.b64encode(script).decode() + " | base64 -d | sh"


def read_listing(lines):
    """{path: (size, time)} from list_command's output. A list that isn't complete is an error, never a
    short list: what's missing from it would look like songs to remove from the card."""
    lines = [line.strip() for line in lines]
    if START not in lines or END not in lines:
        raise FixError("The server didn't give its list of files (see Details). Can you log in to it with "
                       "PuTTY using the same login as the WinSCP site?")
    try:
        data = gzip.decompress(base64.b64decode("".join(lines[lines.index(START) + 1:lines.index(END)])))
    except (OSError, EOFError, ValueError):
        raise FixError("The server's list of files didn't arrive in one piece. Try again.")
    files, trouble, code = {}, [], None
    for item in data.decode("utf-8", errors="surrogateescape").split("\0"):
        m = re.match(r"(\d+)\t(-?\d+)(?:\.\d*)?\t(.+)$", item, re.S)
        if m:
            if wanted(m.group(3)):
                files[m.group(3)] = (int(m.group(1)), int(m.group(2)))
        elif item.startswith("END\t"):
            code = item[4:]
        elif item.strip():
            trouble.append(readable(item.strip()))
    if code != "0" or trouble:
        raise FixError("The server couldn't list all of its music folder, so nothing was compared. It said: "
                       + (" ".join(trouble)[:300] or "nothing"))
    if not any(is_song(f) for f in files):
        raise FixError("There's no music in the server's folder. Is its music drive on, and is the folder in "
                       "Settings right?")
    return files


def scan(root, on_file=None):
    """{path: (size, time)} of the music (and covers) in a folder. A folder that can't be read is an
    error: its songs would look missing."""
    files, folders = {}, [""]
    while folders:
        folder = folders.pop()
        try:
            with os.scandir(full(root, folder)) as entries:
                for e in entries:
                    rel = f"{folder}/{e.name}" if folder else e.name
                    if e.is_dir():
                        if not e.name.startswith(".") and e.name.lower() not in SKIP_DIRS:
                            folders.append(rel)
                    elif wanted(rel):
                        st = e.stat()
                        files[rel] = (st.st_size, int(st.st_mtime))
                        if on_file:
                            on_file(len(files))
        except OSError as e:
            raise FixError(f"Couldn't read the folder “{folder or root}”: {e.strerror or e}")
    return files


# ---------- telling files apart ----------

def _flac_start(f):
    """Leaves [f] after the "fLaC" mark (some files have an ID3 tag before it); False if it's no FLAC."""
    head = f.read(10)
    skip = 0
    if head[:3] == b"ID3" and len(head) == 10:
        skip = 10 + (head[6] << 21 | head[7] << 14 | head[8] << 7 | head[9])
    f.seek(skip)
    return f.read(4) == b"fLaC"


def sound_id(path):
    """The fingerprint of its sound that a FLAC file carries, or None (another format, or it has none)."""
    try:
        with open(path, "rb") as f:
            if not _flac_start(f):
                return None
            block = f.read(38)
    except OSError:
        return None
    if len(block) < 38 or block[0] & 0x7F != 0 or not any(block[22:38]):
        return None
    return block[14:38]  # sample rate, length and the MD5 of the sound


def quick_id(path):
    """A fingerprint of the parts of a file that differ when songs or tags differ: everything before
    the sound (FLAC) or the first 256 KB, and the end. None if it can't be read."""
    try:
        with open(path, "rb") as f:
            size = os.fstat(f.fileno()).st_size
            upto = 256 << 10
            if _flac_start(f):
                last = False
                while not last:
                    head = f.read(4)
                    if len(head) < 4:
                        break
                    last = bool(head[0] & 0x80)
                    f.seek(int.from_bytes(head[1:], "big"), 1)
                upto = min(f.tell(), size)
            f.seek(0)
            h = hashlib.sha1(f.read(upto))
            f.seek(max(0, size - (64 << 10)))
            h.update(f.read())
            return size, h.digest()
    except OSError:
        return None


def same_bytes(a, b, on_bytes=None):
    """Reads both files to the end. False when they differ or one can't be read (a damaged card)."""
    try:
        with open(a, "rb") as fa, open(b, "rb") as fb:
            while True:
                x, y = fa.read(CHUNK), fb.read(CHUNK)
                if x != y:
                    return False
                if not x:
                    return True
                if on_bytes and on_bytes(len(x)) is False:
                    return True  # stopped: nothing wrong so far
    except OSError:
        return False


# ---------- the plan ----------

class Plan:
    """What makes the card match. Files go by their name on the card, which nearly always is the server's."""

    def __init__(self, server, card):
        self.server, self.card = server, card  # as they were listed
        self.files = {}      # {name on the card: (size, time)} of everything the card could have
        self.source = {}     # the path on the server (or this PC), where that's another one
        self.renamed = {}    # {name on the card: why it can't keep its own}
        self.pc_only = set()  # not on the server, only on this PC
        self.moves = []      # (where it is, where it belongs)
        self.new = []        # not on the card at all
        self.changed = []    # on the card (after the moves), but not the same file
        self.extras = []     # on the card, but not on the server or this PC
        self.in_the_way = set()  # keys of songs that make place for a moved one (and stay on the card)
        self.on_pc = {}      # {name on the card: path on this PC}, for files the PC has the same copy of
        self.newer = []      # of those, the ones with a newer date on the server: only their size was compared

    @property
    def copies(self):
        return self.new + self.changed

    def origin(self, f):
        return self.source.get(f, f)

    def side(self, f):
        """Which of the page's three lists a file is in."""
        return "renamed" if f in self.renamed else "pc" if f in self.pc_only else "server"

    @property
    def matches(self):
        return not (self.moves or self.extras or any(f not in self.pc_only for f in self.copies))

    def room_needed(self, copies):
        """Free space copying these needs at most: a file is only replaced once its new copy is complete."""
        def on_card(size):
            return (size + CLUSTER - 1) // CLUSTER * CLUSTER
        if not copies:
            return 0
        sizes = {f: on_card(self.files[f][0]) for f in copies}
        old = {key(d): self.card[s][0] for s, d in self.moves}
        by_key = {key(f): size for f, (size, _) in self.card.items()}
        need = sum(sizes[f] for f in self.new if f in sizes)
        for f in (f for f in self.changed if f in sizes):
            # Downloads arrive all at once, so there the old and the new one are both on the card for a while.
            need += sizes[f] if f not in self.on_pc else max(0, sizes[f] - old.get(key(f), by_key.get(key(f), 0)))
        return need + max(sizes.values())


def _close(a, b):
    return abs(a - b) <= SAME_TIME_S


def _likeness(a, b):
    """How much two paths look alike: picks between several copies of the same song."""
    pa, pb = [[cm.norm(x) for x in p.split("/")] for p in (a, b)]
    title = [re.sub(r"^\d+", "", p[-1]) for p in (pa, pb)]
    return (title[0] == title[1], pa[-2:-1] == pb[-2:-1], len(set(pa) & set(pb)))


def make_plan(server, card, pc, card_root, pc_root, damaged=(), progress=None, given=None):
    """Compares the three lists. [damaged]: files (names on the card) whose copy on the card is known to be bad.
    [progress] gets a line of text and how far it is; it can raise Stopped. [given]: see card_names."""
    progress = progress or (lambda *_: None)
    plan = Plan(server, card)
    pc_by_key = {key(f): f for f in pc}
    taken, folders, same_key = {}, {}, defaultdict(list)
    for f in server:
        same_key[key(f)].append(f)
    used = set()  # files on this PC that are a copy of the server's

    def add(names, listed):
        for f, (source, why) in names.items():
            plan.files[f] = listed[source]
            if source != f:
                plan.source[f] = source
            if why:
                plan.renamed[f] = why
    names = card_names(sorted(server), given, taken, folders)
    add(names, server)
    for f, (source, _) in names.items():
        # This PC's copy stands in for the server's when it's as big and wasn't changed since the upload.
        p = pc_by_key.get(key(source))
        if len(same_key[key(source)]) > 1:
            p = source if source in pc else None  # two that differ in capitals: only its very own
        elif p is None and key(f) not in same_key:
            p = pc_by_key.get(key(f))
        if p and pc[p][0] == server[source][0] and pc[p][1] <= server[source][1] + SAME_TIME_S:
            plan.on_pc[f] = p
            used.add(p)
            if pc[p][1] < server[source][1] - SAME_TIME_S:
                plan.newer.append(f)
    only_here = card_names(sorted(f for f in pc if key(f) not in same_key and f not in used), given, taken, folders)
    add(only_here, pc)
    for f, (source, _) in only_here.items():
        plan.pc_only.add(f)
        plan.on_pc[f] = source

    files, ids = plan.files, {}

    def fingerprint(kind, root, rel):
        at = (kind, root, rel)
        if at not in ids:
            ids[at] = kind(full(root, rel))
        return ids[at]

    def pc_id(kind, f):
        return fingerprint(kind, pc_root, plan.on_pc[f]) if f in plan.on_pc else None

    def same_file(c, f):
        """Whether the card's file [c] is the server's file [f]. None: only its size could be compared."""
        if card[c][0] != files[f][0]:
            return False
        if _close(card[c][1], files[f][1]) or (f in plan.on_pc and _close(card[c][1], pc[plan.on_pc[f]][1])):
            return True
        if f not in plan.on_pc:
            return None
        a = fingerprint(quick_id, card_root, c)
        return a is not None and a == pc_id(quick_id, f)

    def same_sound(c, f):
        a = fingerprint(sound_id, card_root, c) if c.lower().endswith(".flac") else None
        return a is not None and a == pc_id(sound_id, f)

    at_key = defaultdict(list)
    for c in card:
        at_key[key(c)].append(c)
    found, exact, free = {}, set(), set(card)

    def take(f, c, is_exact):
        found[f] = c
        free.discard(c)
        if is_exact:
            exact.add(f)

    pc_places = {key(f) for f in only_here}

    def match(need):
        """Finds the card's copy of each of these files."""
        # 1. Files that are where they belong.
        for i, f in enumerate(need):
            progress("Comparing the card", i, len(need))
            here = sorted((c for c in at_key[key(f)] if c in free), key=lambda c: c != f)
            for c in here:
                if same_file(c, f) is not False:
                    take(f, c, True)
                    break
            else:
                for c in here:
                    if same_sound(c, f):
                        take(f, c, False)
                        break

        # 2. The same file somewhere else on the card.
        by_size = defaultdict(list)
        for c in free:
            by_size[(card[c][0], os.path.splitext(c)[1].lower())].append(c)
        missing = [f for f in need if f not in found]
        for i, f in enumerate(missing):
            progress("Looking for songs in other folders", i, len(missing))
            for c in sorted(by_size[(files[f][0], os.path.splitext(f)[1].lower())],
                            key=lambda c: (_likeness(c, f), c), reverse=True):
                if c not in free:
                    continue
                # Size and time alone aren't enough here: another song or cover can have the same.
                if f not in plan.on_pc:
                    # Covers all have the same name, so one that belongs to this PC's own music stays there.
                    same = _likeness(c, f)[0] and (is_song(f) or key(c) not in pc_places)
                elif _close(card[c][1], files[f][1]) and same_sound(c, f):
                    same = True
                else:
                    a = fingerprint(quick_id, card_root, c)
                    same = a is not None and a == pc_id(quick_id, f)
                if same:
                    take(f, c, True)
                    break

        # 3. The same song with other tags or another cover: moved, then replaced by the newer file.
        by_sound = defaultdict(list)
        if any(f not in found and f in plan.on_pc for f in need):
            for i, c in enumerate(sorted(free)):
                progress("Looking for songs with other tags", i, len(free))
                sound = fingerprint(sound_id, card_root, c) if c.lower().endswith(".flac") else None
                if sound:
                    by_sound[sound].append(c)
        for f in need:
            if f in found or not by_sound:
                continue
            for c in sorted(by_sound.get(pc_id(sound_id, f), ()), key=lambda c: (_likeness(c, f), c), reverse=True):
                if c in free:
                    take(f, c, False)
                    break

    # The server's files first: one that's only on this PC may be an old place of theirs.
    match(list(names))
    match(list(only_here))
    need = list(plan.files)

    damaged = set(damaged)
    for f in need:
        c = found.get(f)
        if c is not None:
            if c != f:
                plan.moves.append((c, f))
            if f not in exact or f in damaged:
                plan.changed.append(f)
        in_the_way = [x for x in at_key[key(f)] if x in free]
        if c is None:
            free.difference_update(in_the_way)  # shown as different, and replaced by the copy
            (plan.changed if in_the_way else plan.new).append(f)
        elif in_the_way and c != f:
            plan.in_the_way.add(key(f))

    # The card may have a song under a name someone gave it, because the server's isn't allowed there: that's no extra.
    refused = {(files[f][0], os.path.splitext(f)[1].lower()) for f in plan.renamed if f not in found}
    free = {c for c in free if (card[c][0], os.path.splitext(c)[1].lower()) not in refused}

    # Songs that aren't on the server or this PC, and covers of albums that are gone from their folder.
    def folder(path):
        return key(path.rpartition("/")[0])
    had_songs = {folder(c) for c in card if is_song(c)}
    has_songs = {folder(f) for f in need if is_song(f)}
    plan.extras = sorted(c for c in free if is_song(c) or (folder(c) in had_songs and folder(c) not in has_songs))
    return plan


# ---------- doing it ----------

def make_folder(root, rel, names):
    """Makes a folder on the card. One that differs only in capitals (or in how its accents are written)
    gets the right name: Windows would quietly keep the old one. Returns the renames it did.
    [names] remembers which folders were already looked at."""
    renamed, parent = [], ""
    for part in rel.split("/") if rel else ():
        here = f"{parent}/{part}" if parent else part
        if here not in names:
            existing = os.listdir(full(root, parent))
            if part not in existing:
                other = next((n for n in existing if key(n) == key(part) and os.path.isdir(
                    full(root, f"{parent}/{n}" if parent else n))), None)
                if other is None:
                    os.mkdir(full(root, here))
                else:
                    old = f"{parent}/{other}" if parent else other
                    rename(root, old, here)
                    renamed.append((old, here))
            names.add(here)
        parent = here
    return renamed


def rename(root, old, new):
    """Also when only the capitals differ, which a card takes for the same name."""
    if key(old) == key(new):
        middle = old + "~"
        os.rename(full(root, old), full(root, middle))
        try:
            os.rename(full(root, middle), full(root, new))
        except OSError:
            os.rename(full(root, middle), full(root, old))
            raise
    else:
        os.replace(full(root, old), full(root, new))


def free_name(root, rel):
    stem, ext = os.path.splitext(rel)
    n = 1
    while os.path.lexists(full(root, f"{stem} (other {n}){ext}")):
        n += 1
    return f"{stem} (other {n}){ext}"


def move_files(root, plan, done=None, failed=None, stopped=lambda: False):
    """Moves songs to their folders. Two songs can swap places: the one in the way steps aside first."""
    where = {dst: src for src, dst in plan.moves}  # where each file is now
    at = {key(src): dst for src, dst in plan.moves}  # and the other way round
    names, old_folders = set(), {src.rpartition("/")[0] for src, _ in plan.moves}

    def follow(renames):
        for old, new in renames:
            for dst, src in list(where.items()):
                if src.startswith(old + "/"):
                    where[dst] = new + src[len(old):]
            for folder in [f for f in old_folders if f == old or f.startswith(old + "/")]:
                old_folders.discard(folder)
                old_folders.add(new + folder[len(old):])

    aside = 0
    for src, dst in plan.moves:
        if stopped():
            break
        first = where[dst]
        try:
            follow(make_folder(root, dst.rpartition("/")[0], names))
            now = where[dst]
            if now != dst:
                if key(now) != key(dst) and os.path.lexists(full(root, dst)):
                    other = at.get(key(dst))
                    if other is not None and other in where and key(where[other]) == key(dst):
                        aside += 1
                        folder, _, name = where[other].rpartition("/")
                        away = (folder + "/" if folder else "") + f"~moving {aside} {name}"
                        os.rename(full(root, where[other]), full(root, away))
                        where[other] = away
                    elif key(dst) in plan.in_the_way:
                        os.rename(full(root, dst), full(root, free_name(root, dst)))
                    else:
                        raise FileExistsError(17, "There's another file with that name")
                rename(root, now, dst)
            del where[dst]
            if done:
                done(src, dst)
        except OSError as e:
            if not os.path.isdir(root):
                raise FixError("The card is gone. Put it back in and compare again.")
            if failed:
                failed(first, e)
    remove_empty(root, old_folders)


def remove_empty(root, folders):
    """Removes folders that hold nothing any more, and the folders above them that end up empty."""
    for folder in sorted(folders, key=lambda f: -f.count("/")):
        while folder:
            path = full(root, folder)
            try:
                left = os.listdir(path)
                if any(n.lower() not in JUNK for n in left):
                    break
                for n in left:
                    os.remove(os.path.join(path, n))
                os.rmdir(path)
            except OSError:
                break
            folder = folder.rpartition("/")[0]


def temp_folder(root):
    path = full(root, TEMP_DIR)
    os.makedirs(path, exist_ok=True)
    return path


def clear_temp(root):
    shutil.rmtree(full(root, TEMP_DIR), ignore_errors=True)


def put_in_place(root, part, rel, size, mtime, names):
    """A complete copy in the temporary folder gets its name; only then is an older file gone."""
    got = os.path.getsize(part)
    if got != size:
        raise OSError(5, f"Only {got:,} of {size:,} bytes arrived")
    make_folder(root, rel.rpartition("/")[0], names)
    try:
        os.utime(part, (mtime, mtime))
    except (OSError, ValueError, OverflowError):
        pass  # a date the card can't hold: the next comparison looks at the contents instead
    os.replace(part, full(root, rel))


def copy_file(src, part, on_bytes=None):
    """Copies to [part]. Returns False when [on_bytes] says to stop."""
    with open(src, "rb") as a, open(part, "wb") as b:
        while True:
            data = a.read(CHUNK)
            if not data:
                break
            b.write(data)
            if on_bytes and on_bytes(len(data)) is False:
                return False
        b.flush()
        os.fsync(b.fileno())
    return True


def remove_files(root, files, done=None, failed=None, stopped=lambda: False):
    for f in files:
        if stopped():
            break
        try:
            os.remove(full(root, f))
            if done:
                done(f)
        except OSError as e:
            if not os.path.isdir(root):
                raise FixError("The card is gone. Put it back in and compare again.")
            if failed:
                failed(f, e)
    remove_empty(root, {f.rpartition("/")[0] for f in files})


# ---------- downloads (WinSCP) ----------

def link_folder():
    """A name nobody else can guess, for a short-lived folder on the server."""
    return "/tmp/music-tools-" + secrets.token_hex(12)


def download_lines(remote, links, jobs, at_once=50):
    """WinSCP script lines that fetch files: [(path in the server's folder [remote], file on this PC)].

    WinSCP reads some names in its own way: [ ] * ? anywhere in a path make it a pattern, and then "B.flac"
    also fetches "b.flac", over it. So every file first gets a plain name (0, 1, 2…) in the folder [links] on
    the server. Those are links: nothing is copied or renamed there. A few at a time, because a command
    can't be endlessly long."""
    def q(text):
        return b"'" + text.encode("utf-8", "surrogateescape").replace(b"'", b"'\\''") + b"'"
    link = [b"ln -s -- " + b'"$PWD"/' + q(rel) + b" " + q(f"{links}/{i}") for i, (rel, _) in enumerate(jobs)]
    return ["call " + _packed(b"mkdir -m 700 -- " + q(links)),
            *("call " + _packed(b"\n".join([b"cd -- " + q(remote) + b" || exit", *link[i:i + at_once]])) for i in range(0, len(link), at_once)),
            *(f'get -transfer=binary -preservetime -resumesupport=off "{links}/{i}" "' + to.replace('"', '""') + '"'
              for i, (_, to) in enumerate(jobs)),
            "call " + _packed(b"rm -r -- " + q(links))]
