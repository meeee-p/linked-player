"""
Reads the tags and cover art that check_music_names.py compares with the folder and file names.
Pure Python (no packages to install): FLAC (Vorbis comments + PICTURE), MP3 (ID3v2.3/2.4), M4A/ALAC
(iTunes atoms), Ogg Vorbis/Opus (comments). Other types return no tags and are skipped.

    tags = read_tags(path)  # {"artist", "albumartist", "album", "title", "track", "disc", "date"}
                            # plus "_art": (width, height, bytes) of the first embedded picture or None
    image_size(data)        # (width, height) of JPEG/PNG bytes, or None
"""
import struct


def image_size(data):
    """(width, height) of a JPEG or PNG image, or None."""
    if data[:8] == b"\x89PNG\r\n\x1a\n" and len(data) >= 24:
        return struct.unpack(">II", data[16:24])
    if data[:2] == b"\xff\xd8":
        i = 2
        while i + 9 < len(data):
            if data[i] != 0xFF:
                i += 1
                continue
            marker = data[i + 1]
            if marker in (0xD8, 0x01) or 0xD0 <= marker <= 0xD7:
                i += 2
                continue
            length = struct.unpack(">H", data[i + 2:i + 4])[0]
            if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC):
                h, w = struct.unpack(">HH", data[i + 5:i + 9])
                return w, h
            i += 2 + length
    return None


def image_file_size(path):
    try:
        with open(path, "rb") as f:
            return image_size(f.read(512 * 1024))
    except OSError:
        return None


def _vorbis_comments(data, out):
    """Parses a Vorbis comment block (FLAC and Ogg share it)."""
    try:
        n = struct.unpack("<I", data[:4])[0]
        i = 4 + n
        count = struct.unpack("<I", data[i:i + 4])[0]
        i += 4
        for _ in range(count):
            ln = struct.unpack("<I", data[i:i + 4])[0]
            i += 4
            entry = data[i:i + ln].decode("utf-8", "replace")
            i += ln
            if "=" in entry:
                k, v = entry.split("=", 1)
                k = k.lower()
                key = {"tracknumber": "track", "discnumber": "disc", "year": "date",
                       "album artist": "albumartist", "album_artist": "albumartist"}.get(k, k)
                out.setdefault(key, v)
    except (struct.error, IndexError):
        pass


def _flac(f, out):
    if f.read(4) != b"fLaC":
        return
    last = False
    while not last:
        header = f.read(4)
        if len(header) < 4:
            return
        last = bool(header[0] & 0x80)
        kind = header[0] & 0x7F
        size = int.from_bytes(header[1:4], "big")
        if kind == 4:
            _vorbis_comments(f.read(size), out)
        elif kind == 6 and out.get("_art") is None:
            block = f.read(size)
            try:
                i = 4
                mlen = struct.unpack(">I", block[i:i + 4])[0]; i += 4 + mlen
                dlen = struct.unpack(">I", block[i:i + 4])[0]; i += 4 + dlen
                w, h = struct.unpack(">II", block[i:i + 8]); i += 16
                plen = struct.unpack(">I", block[i:i + 4])[0]; i += 4
                size_wh = image_size(block[i:i + plen]) or (w, h)
                out["_art"] = (size_wh[0], size_wh[1], plen)
            except struct.error:
                pass
        else:
            f.seek(size, 1)


def _syncsafe(b):
    return (b[0] << 21) | (b[1] << 14) | (b[2] << 7) | b[3]


def _id3_text(frame):
    enc, body = frame[0], frame[1:]
    codec = {0: "latin-1", 1: "utf-16", 2: "utf-16-be", 3: "utf-8"}.get(enc, "latin-1")
    return body.decode(codec, "replace").split("\x00")[0].strip()


def _mp3(f, out):
    header = f.read(10)
    if header[:3] != b"ID3":
        return
    version = header[3]
    size = _syncsafe(header[6:10])
    data = f.read(size)
    names = {"TPE1": "artist", "TPE2": "albumartist", "TALB": "album", "TIT2": "title", "TRCK": "track",
             "TPOS": "disc", "TDRC": "date", "TYER": "date"}
    i = 0
    if header[5] & 0x40 and len(data) > 4:  # extended header
        i = _syncsafe(data[:4]) if version == 4 else struct.unpack(">I", data[:4])[0] + 4
    while i + 10 <= len(data):
        fid = data[i:i + 4].decode("latin-1", "replace")
        if not fid.strip("\x00"):
            break
        fsize = _syncsafe(data[i + 4:i + 8]) if version == 4 else struct.unpack(">I", data[i + 4:i + 8])[0]
        body = data[i + 10:i + 10 + fsize]
        i += 10 + fsize
        if fid in names and body:
            out.setdefault(names[fid], _id3_text(body))
        elif fid == "APIC" and out.get("_art") is None and body:
            # encoding, mime\0, picture type, description\0, data
            enc = body[0]
            j = body.index(b"\x00", 1) + 1
            j += 1
            if enc in (1, 2):
                while j + 1 < len(body) and body[j:j + 2] != b"\x00\x00":
                    j += 2
                j += 2
            else:
                j = body.index(b"\x00", j) + 1
            pic = body[j:]
            wh = image_size(pic)
            out["_art"] = (wh[0], wh[1], len(pic)) if wh else (0, 0, len(pic))


def _mp4_atoms(f, end, out, path=()):
    while f.tell() + 8 <= end:
        start = f.tell()
        head = f.read(8)
        size, kind = struct.unpack(">I4s", head)
        if size == 1:
            size = struct.unpack(">Q", f.read(8))[0]
        elif size == 0:
            size = end - start
        if size < 8:
            return
        stop = start + size
        name = kind.decode("latin-1")
        if name in ("moov", "udta", "ilst"):
            _mp4_atoms(f, stop, out, path + (name,))
        elif name == "meta":
            f.seek(4, 1)
            _mp4_atoms(f, stop, out, path + (name,))
        elif path and path[-1] == "ilst":
            body = f.read(min(size - 8, 16 * 1024 * 1024))
            if body[4:8] == b"data":
                value = body[16:struct.unpack(">I", body[:4])[0]]
                key = {"\xa9ART": "artist", "aART": "albumartist", "\xa9alb": "album", "\xa9nam": "title",
                       "\xa9day": "date"}.get(name)
                if key:
                    out.setdefault(key, value.decode("utf-8", "replace"))
                elif name in ("trkn", "disk") and len(value) >= 6:
                    num, total = struct.unpack(">HH", value[2:6])
                    out.setdefault("track" if name == "trkn" else "disc", f"{num}/{total}" if total else str(num))
                elif name == "covr" and out.get("_art") is None:
                    wh = image_size(value)
                    out["_art"] = (wh[0], wh[1], len(value)) if wh else (0, 0, len(value))
        f.seek(stop)


def _mp4(f, out):
    f.seek(0, 2)
    end = f.tell()
    f.seek(0)
    _mp4_atoms(f, end, out)


def _ogg(f, out):
    data = f.read(256 * 1024)
    for marker in (b"\x03vorbis", b"OpusTags"):
        i = data.find(marker)
        if i >= 0:
            _vorbis_comments(data[i + len(marker):], out)
            return


def read_tags(path):
    """The tags of one music file (lower-case keys), plus "_art". Unreadable files give {}."""
    out = {"_art": None}
    ext = path.rsplit(".", 1)[-1].lower()
    reader = {"flac": _flac, "mp3": _mp3, "m4a": _mp4, "alac": _mp4, "mp4": _mp4, "aac": _mp4,
              "ogg": _ogg, "opus": _ogg}.get(ext)
    if not reader:
        return {}
    try:
        with open(path, "rb") as f:
            reader(f, out)
    except (OSError, struct.error, ValueError):
        return out
    return out
