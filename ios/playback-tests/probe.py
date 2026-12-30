"""Temporary: gives the files of probe.sh, with their size or without (?chunk=1), at ?rate bytes a second."""
import os, sys, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
SEEN = set()
class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def do_GET(self):
        u = urllib.parse.urlparse(self.path); q = dict(urllib.parse.parse_qsl(u.query))
        name, chunk = os.path.basename(u.path), "chunk" in q
        if u.path == "/rest/ping":
            b = b'{"subsonic-response":{"status":"ok"}}'
            self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b); return
        if u.path == "/rest/stream":  # id: "3-s.flac"; converted the first time it's asked for
            name = q["id"].split("-", 1)[1].replace("short", "s.flac")
            if q.get("format") == "mp3":
                name, chunk = "s-conv.mp3", q["id"] not in SEEN
                SEEN.add(q["id"])
        elif u.path.startswith("/rest/"): self.send_error(404); return
        data = open(os.path.join(sys.argv[1], name), "rb").read()
        if u.path == "/rest/stream" and "short" in q["id"]: data = data[:len(data) - 160000]  # the conversion broke off 4 s early
        start, end = 0, len(data)
        r = self.headers.get("Range")
        if r and not chunk:
            a, b = r.split("=")[1].split("-"); start, end = int(a), int(b) + 1 if b else len(data)
            self.send_response(206); self.send_header("Content-Range", f"bytes {start}-{end-1}/{len(data)}")
        else: self.send_response(200)
        self.send_header("Accept-Ranges", "none" if chunk else "bytes")
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header(*(("Transfer-Encoding", "chunked") if chunk else ("Content-Length", str(end - start))))
        self.end_headers(); rate = float(q.get("rate", 4e6))
        try:
            while start < end:
                b = data[start:min(end, start + 32768)]; start += len(b)
                self.wfile.write(b"%x\r\n%s\r\n" % (len(b), b) if chunk else b); time.sleep(len(b) / rate)
            if chunk: self.wfile.write(b"0\r\n\r\n")
        except OSError: self.close_connection = True
class S(ThreadingHTTPServer): daemon_threads = True; request_queue_size = 128
S(("127.0.0.1", 8100), H).serve_forever()
