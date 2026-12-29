"""A made-up music server that answers /song like Navidrome 0.64 answers /rest/stream, with faults on
request. Song: `dur` seconds of silent 320 kbps MP3. Query:
  id=…          one song (its state is kept per id)
  dur=20        length in seconds
  conv=S        converted on first request, which takes S seconds: until then no ranges, the size only
                promised (2.4% too much) with est=1, or chunked without
  rate=N        bytes a second for each connection
  drop=N        the first connection to get to byte N is cut there
  down=S        after that cut (or from the first request, with drop=-1) every request is refused for S s
  hang=N        the first connection to get to byte N goes quiet there, and stays open
  noparts=1     asked for a part, it sends the whole song from the start (and never says that it does)
  fail=CODE     every request is answered with that status
  json=1        every request is answered 200 with an error as text (as Subsonic servers do)
/whole?id=…     the song as it is, without any of that
/rest/stream    as /song, with all of that inside the id, as "dur=12;conv=1;n=3" (for the real app)
"""
import socket, struct, sys, threading, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

T0 = time.time()
STATE, LOCK = {}, threading.Lock()


def mp3(seconds):
    out, frac = bytearray(b"ID3\x04\x00\x00\x00\x00\x00\x65" + bytes(101)), 0
    for _ in range(int(seconds * 44100 / 1152) + 1):
        frac += 144 * 320000 % 44100
        pad = frac >= 44100
        if pad:
            frac -= 44100
        # Silence; the bytes left over in each frame count up, so a piece in the wrong place shows.
        out += bytes([0xFF, 0xFB, 0xE2 if pad else 0xE0, 0x64]) + bytes(1044 + pad - 8) + struct.pack(">I", len(out))
    return bytes(out)


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def say(self, text):
        print(f"[{time.time() - T0:6.1f}] server {self.q['id']:8} {self.headers.get('Range', '-'):22} {text}", flush=True)

    def cut(self):
        self.connection.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
        self.connection.close()
        self.close_connection = True

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        q = self.q = dict(urllib.parse.parse_qsl(u.query))
        if u.path == "/rest/stream" and "id" in q:
            q.update(urllib.parse.parse_qsl(q["id"], separator=";"))
        if u.path == "/rest/ping":  # the app looks whether its server is there
            body = b'{"subsonic-response":{"status":"ok"}}'
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        if "id" not in q:
            return self.send_error(404)
        with LOCK:
            s = STATE.setdefault(q["id"], {"first": time.time(), "dropped": 0, "hung": False, "data": mp3(float(q.get("dur", 20)))})
        if u.path == "/whole":
            self.send_response(200)
            self.send_header("Content-Length", str(len(s["data"])))
            self.end_headers()
            return self.wfile.write(s["data"])
        data, conv = s["data"], float(q.get("conv", 0))
        down, drop, hang = float(q.get("down", 0)), int(q.get("drop", 0)), int(q.get("hang", 0))
        if drop == -1 and time.time() - s["first"] < down or s["dropped"] and time.time() - s["dropped"] < down:
            self.say("REFUSED")
            return self.cut()
        if "fail" in q:
            self.say("answered " + q["fail"])
            self.send_response(int(q["fail"]))
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if "json" in q:
            body = b'{"subsonic-response":{"status":"failed","error":{"code":70,"message":"data not found"}}}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        done = time.time() - s["first"] >= conv
        start, end = 0, len(data)
        rng = self.headers.get("Range")
        if done:
            if rng and "noparts" not in q:
                a, b = rng.split("=")[1].split("-")
                start, end = int(a), min(int(b) + 1 if b else len(data), len(data))
                if start >= len(data):
                    self.say("416")
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{len(data)}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                self.send_response(206)
                self.send_header("Content-Range", f"bytes {start}-{end - 1}/{len(data)}")
            else:
                self.send_response(200)
            if "noparts" not in q:
                self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(end - start))
        else:
            self.send_response(200)
            self.send_header("Accept-Ranges", "none")
            if q.get("est"):
                self.send_header("Content-Length", str(int(float(q.get("dur", 20)) * 320 / 8 * 1024)))
            else:
                self.send_header("Transfer-Encoding", "chunked")
        chunked = not done and not q.get("est")
        self.send_header("Content-Type", "audio/mpeg")
        self.end_headers()
        self.say(f"{'ready' if done else 'converting'} from {start}")
        if self.command == "HEAD":
            return
        rate, at, t0 = float(q.get("rate", 1e9)), start, time.time()
        try:
            while at < end:
                have = end if done else min(end, int(len(data) * (time.time() - s["first"]) / conv)) if conv else end
                n = min(16384, have - at, int(rate * (time.time() - t0)) + 8192 - (at - start))
                if n <= 0:
                    time.sleep(0.02)
                    continue
                if drop > 0 and not s["dropped"] and at + n > drop:
                    s["dropped"] = time.time()
                    self.say(f"DROPPED at {at}")
                    return self.cut()
                if hang and not s["hung"] and at + n > hang:
                    s["hung"] = True
                    self.say(f"HANGS at {at}")
                    time.sleep(600)
                    return self.cut()
                b = data[at:at + n]
                self.wfile.write(b"%x\r\n%s\r\n" % (len(b), b) if chunked else b)
                at += n
            if chunked:
                self.wfile.write(b"0\r\n\r\n")
            if not done:
                self.close_connection = True  # fewer bytes than promised: Go closes the connection
            self.say(f"sent all to {at}")
        except OSError as e:
            self.say(f"client left at {at}")
            self.close_connection = True


class S(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 128

    def handle_error(self, *a):
        pass


if __name__ == "__main__":
    server = S(("127.0.0.1", int(sys.argv[1]) if len(sys.argv) > 1 else 8099), H)
    print("port", server.server_port, flush=True)  # 0 as the port takes any free one
    server.serve_forever()
