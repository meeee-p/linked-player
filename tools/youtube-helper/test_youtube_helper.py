#!/usr/bin/env python3
"""The YouTube helper against a made-up YouTube that is slow to answer, drops the line and forgets
addresses. Needs neither the internet nor yt-dlp."""
import http.client, json, os, sys, threading, time, unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import youtube_helper as helper

helper.log = lambda text: None
OWNER = "me@example.com"
SOUND = bytes(i * 7 % 251 for i in range(300_000))


def serve(handler):
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    server.daemon_threads = True
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


class MadeUpYouTube:
    """[drop_after]: each answer ends early after so many bytes. [dies_at]: an address stops working
    once a request starts at or after that byte. [dead]: every address is refused."""

    def __init__(self, drop_after=None, dies_at=None, dead=False, knows_size=True, live=3600, other_version=False):
        self.opened, self.knows_size, self.live, self.other_version = 0, knows_size, live, other_version
        me = self

        class Files(BaseHTTPRequestHandler):
            def do_GET(self):
                first, last = map(int, self.headers["Range"].removeprefix("bytes=").split("-"))
                n = int(self.path.split("n=")[1].split("&")[0])
                if dead or (dies_at is not None and n == 1 and first >= dies_at):
                    self.send_error(403)
                    return
                last = min(last, len(SOUND) - 1)
                self.send_response(206)
                self.send_header("Content-Range", f"bytes {first}-{last}/{len(SOUND)}")
                self.send_header("Content-Length", str(last - first + 1))
                self.end_headers()
                self.wfile.write(SOUND[first : last + 1][:drop_after])

            def log_message(self, *args):
                pass

        self.server = serve(Files)

    def version(self):
        return "2026.12.12"

    def search(self, text):
        if text == "broken":
            raise helper.Problem("YouTube Music didn't answer the search.")
        cover = [{"url": "https://covers.example/x=w60-h60-l90-rj"}, {"url": "https://covers.example/x=w120-h120-l90-rj"}]
        good = {"videoId": "abcdefghij1", "title": "Slow Orbit", "artists": [{"name": "Kepler"}, {"name": "Maren Vale"}], "album": {"name": "Orbit"}, "duration_seconds": 252, "thumbnails": cover}
        return [good, {**good, "videoId": None}, {**good, "isAvailable": False}, {"videoId": "abcdefghij2", "title": "Bare", "album": None}]

    def open(self, song):
        time.sleep(0.05)
        if song == "unavailable":
            raise helper.Problem("This song isn't available on YouTube here.")
        self.opened += 1
        address = f"http://127.0.0.1:{self.server.server_port}/a?n={self.opened}&expire={int(time.time()) + 300 + self.live}"
        return {"url": address, "headers": {}, "size": len(SOUND) if self.knows_size else 0, "codec": "mp4a" if self.other_version and self.opened > 1 else "opus", "bitrate": 140, "type": "audio/webm"}


class HelperTest(unittest.TestCase):
    def ask(self, path, youtube=None, user=OWNER, only=OWNER, **headers):
        self.youtube = youtube or MadeUpYouTube()
        server = serve(helper.make_handler(self.youtube, only))
        self.port = server.server_port
        return self.again(path, user, **headers)

    def again(self, path, user=OWNER, **headers):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=20)
        c.request("GET", path, headers={**({helper.USER_HEADER: user} if user else {}), **headers})
        r = c.getresponse()
        try:
            body = r.read()
        except http.client.IncompleteRead as e:
            body = e.partial
        c.close()
        return r, body

    def test_only_the_owner_gets_an_answer(self):
        self.assertEqual(self.ask("/status")[0].status, 200)
        self.assertEqual(self.ask("/status", user=OWNER.upper())[0].status, 200)
        for path in ("/status", "/search?q=x", "/song/abcdefghij1", "/stream/abcdefghij1"):
            self.assertEqual(self.ask(path, user="friend@example.com")[0].status, 403)
            self.assertEqual(self.ask(path, user=None)[0].status, 403)
        # Not set up yet: nobody, also not someone without a name.
        self.assertEqual(self.ask("/status", user=None, only="")[0].status, 403)

    def test_search(self):
        r, body = self.ask("/search?q=orbit")
        songs = json.loads(body)["songs"]
        self.assertEqual(songs[0], {"id": "abcdefghij1", "title": "Slow Orbit", "artists": ["Kepler", "Maren Vale"], "album": "Orbit", "duration": 252, "cover": "https://covers.example/x=w544-h544-l90-rj"})
        self.assertEqual((songs[1]["title"], songs[1]["artists"], songs[1]["album"], songs[1]["cover"], len(songs)), ("Bare", [], "", "", 2))
        self.assertEqual(json.loads(self.again("/search?q=%20")[1]), {"songs": []})
        r, body = self.again("/search?q=broken")
        self.assertEqual((r.status, json.loads(body)["error"]), (502, "YouTube Music didn't answer the search."))

    def test_whole_song_and_parts(self):
        r, body = self.ask("/stream/abcdefghij1")
        self.assertEqual((r.status, body == SOUND, r.headers["Content-Length"]), (200, True, str(len(SOUND))))
        for header, first, last in (("bytes=0-", 0, 299_999), ("bytes=1000-1999", 1000, 1999), ("bytes=299990-999999", 299_990, 299_999), ("bytes=-10", 299_990, 299_999)):
            r, body = self.again("/stream/abcdefghij1", Range=header)
            self.assertEqual((r.status, body == SOUND[first : last + 1], r.headers["Content-Range"]), (206, True, f"bytes {first}-{last}/300000"))
        self.assertEqual(self.again("/stream/abcdefghij1", Range="bytes=300000-")[0].status, 416)
        self.assertEqual(self.youtube.opened, 1)

    def test_size_youtube_doesnt_say(self):
        r, body = self.ask("/stream/abcdefghij1", MadeUpYouTube(knows_size=False))
        self.assertEqual((r.status, body == SOUND), (200, True))

    def test_a_dropped_line_goes_on_where_it_was(self):
        r, body = self.ask("/stream/abcdefghij1", MadeUpYouTube(drop_after=70_000))
        self.assertEqual((body == SOUND, self.youtube.opened), (True, 1))

    def test_an_address_that_stops_working_is_opened_again(self):
        r, body = self.ask("/stream/abcdefghij1", MadeUpYouTube(drop_after=70_000, dies_at=140_000))
        self.assertEqual((body == SOUND, self.youtube.opened), (True, 2))

    def test_another_version_is_never_mixed_in(self):
        r, body = self.ask("/stream/abcdefghij1", MadeUpYouTube(drop_after=70_000, dies_at=140_000, other_version=True))
        self.assertEqual((body == SOUND[:140_000], self.youtube.opened), (True, 2))

    def test_a_song_youtube_never_sends(self):
        r, body = self.ask("/stream/abcdefghij1", MadeUpYouTube(dead=True))
        self.assertEqual(r.status, 502)
        self.assertIn("stopped sending", json.loads(body)["error"])
        self.assertEqual(self.youtube.opened, 1 + helper.REOPENS)

    def test_expired_addresses_arent_used(self):
        self.ask("/song/abcdefghij1", MadeUpYouTube(live=-1))
        self.again("/song/abcdefghij1")
        self.assertEqual(self.youtube.opened, 2)

    def test_asked_twice_at_once_opens_once(self):
        self.ask("/status")
        both = [threading.Thread(target=self.again, args=("/song/abcdefghij1",)) for _ in range(4)]
        [t.start() for t in both]
        [t.join() for t in both]
        self.assertEqual(self.youtube.opened, 1)

    def test_why_a_song_doesnt_open(self):
        r, body = self.ask("/song/unavailable")
        self.assertEqual((r.status, json.loads(body)["error"]), (502, "This song isn't available on YouTube here."))
        self.assertEqual(json.loads(self.again("/song/abcdefghij1")[1]), {"codec": "opus", "bitrate": 140, "size": 300_000})
        for path in ("/song/../../etc", "/stream/", "/stream/abc", "/nothing"):
            self.assertEqual(self.again(path)[0].status, 404)

    def test_reasons_in_plain_words(self):
        for error, words in (
            ("ERROR: Sign in to confirm you’re not a bot", "sign-in from this server"),
            ("Sign in to confirm your age", "age limit"),
            ("This video is only available to Music Premium members", "Premium"),
            ("Video unavailable", "isn't available"),
            ("Requested format is not available", "update the helper"),
            ("nsig extraction failed", "update the helper"),
        ):
            self.assertIn(words, helper.plain_reason(error))


if __name__ == "__main__":
    unittest.main()
