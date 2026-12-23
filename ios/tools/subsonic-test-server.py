"""验证音乐服务器页面用的本机假服务器：python3 -I subsonic-test-server.py 18767，账号 neri / neri-test"""
import colorsys
import hashlib
import http.server
import io
import json
import struct
import sys
import urllib.parse
import wave
import zlib

USER, PASSWORD = "neri", "neri-test"
ARTISTS = ["晚风电台", "Paper Lanterns", "北岸合唱团", "Mono Tide", "橘子海", "Kite Theory", "旧城故事", "Alma Vale"]
ALBUMS = [{"id": f"al{i}", "name": f"{['海边来信', 'Night Bus', '慢慢走', 'Glass Garden', '夏天的尾巴', 'Low Light'][i % 6]} {i + 1}", "artistId": f"ar{i % len(ARTISTS)}",
           "artist": ARTISTS[i % len(ARTISTS)], "songCount": 8, "duration": 1440, "year": 1995 + i % 30, "coverArt": f"al{i}", "created": f"2026-{i % 12 + 1:02}-01T00:00:00Z"} for i in range(75)]
SONGS = [{"id": f"so{i}", "title": f"第 {i % 8 + 1} 首 · {ALBUMS[i // 8]['name']}", "album": ALBUMS[i // 8]["name"], "albumId": f"al{i // 8}", "artist": ALBUMS[i // 8]["artist"],
          "artistId": ALBUMS[i // 8]["artistId"], "track": i % 8 + 1, "duration": 180, "suffix": "wav", "contentType": "audio/wav", "bitRate": 128, "size": 2880044, "coverArt": f"al{i // 8}", "isDir": False}
         for i in range(len(ALBUMS) * 8)]


def cover(seed, size=300):
    hue = int(hashlib.md5(seed.encode()).hexdigest()[:4], 16) / 65535
    rows = b"".join(b"\0" + b"".join(bytes(int(c * 255) for c in colorsys.hsv_to_rgb(hue, 0.55, 0.45 + 0.5 * (x + y) / (2 * size))) for x in range(size)) for y in range(size))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def silence(seconds=180, rate=8000):
    out = io.BytesIO()
    with wave.open(out, "wb") as f:
        f.setnchannels(1)
        f.setsampwidth(2)
        f.setframerate(rate)
        f.writeframes(b"\0\0" * rate * seconds)
    return out.getvalue()


def answer(method, q):
    page = slice(int(q.get("offset", 0)), int(q.get("offset", 0)) + int(q.get("size", 10)))
    if method == "getAlbumList2":
        orders = {"alphabeticalByName": sorted(ALBUMS, key=lambda a: a["name"]), "random": ALBUMS[::-7] + ALBUMS[1::3], "recent": ALBUMS[5:20], "frequent": ALBUMS[20:45]}
        return {"albumList2": {"album": orders.get(q["type"], ALBUMS[::-1])[page]}}
    if method == "getArtists":
        return {"artists": {"index": [{"name": a[0], "artist": [{"id": f"ar{i}", "name": a, "albumCount": sum(x["artistId"] == f"ar{i}" for x in ALBUMS), "coverArt": f"ar{i}"}]} for i, a in enumerate(ARTISTS)]}}
    if method == "getArtist":
        i = int(q["id"][2:])
        return {"artist": {"id": q["id"], "name": ARTISTS[i], "coverArt": q["id"], "album": [a for a in ALBUMS if a["artistId"] == q["id"]]}}
    if method == "getAlbum":
        return {"album": ALBUMS[int(q["id"][2:])] | {"song": [s for s in SONGS if s["albumId"] == q["id"]]}}
    if method == "getPlaylists":
        return {"playlists": {"playlist": [{"id": f"pl{i}", "name": n, "owner": USER, "songCount": 30, "coverArt": f"pl{i}"} for i, n in enumerate(["车上听", "Focus", "周末早晨"])]}}
    if method == "getPlaylist":
        i = int(q["id"][2:])
        return {"playlist": {"id": q["id"], "name": "车上听", "comment": "", "entry": SONGS[i * 40:i * 40 + 30]}}
    if method == "getStarred2":
        return {"starred2": {"song": SONGS[5::23]}}
    if method == "getRandomSongs":
        return {"randomSongs": {"song": SONGS[3::11][: int(q.get("size", 10))]}}
    if method == "getSong":
        return {"song": SONGS[int(q["id"][2:])]}
    if method == "search3":
        def found(items, key, name):
            hits = [x for x in items if q["query"].strip('"').lower() in x[key].lower()]
            start = int(q.get(f"{name}Offset", 0))
            return hits[start:start + int(q.get(f"{name}Count", 20))]
        artists = [{"id": f"ar{i}", "name": a, "coverArt": f"ar{i}"} for i, a in enumerate(ARTISTS)]
        return {"searchResult3": {"song": found(SONGS, "title", "song"), "album": found(ALBUMS, "name", "album"), "artist": found(artists, "name", "artist")}}
    if method == "getLyricsBySongId":
        lines = [{"start": i * 6000, "value": f"第 {i + 1} 句歌词，慢慢地唱"} for i in range(28)]
        return {"lyricsList": {"structuredLyrics": [{"lang": "zh", "synced": True, "line": lines}]}}
    return {}


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, body, kind="application/json"):
        start, end, code = 0, len(body) - 1, 200
        if (asked := self.headers.get("Range", "")).startswith("bytes="):
            a, _, b = asked[6:].partition("-")
            start, end, code = int(a), min(int(b) if b else end, end), 206
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(end - start + 1))
        if code == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(body)}")
        self.end_headers()
        self.wfile.write(body[start:end + 1])

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        q = dict(urllib.parse.parse_qsl(url.query, keep_blank_values=True))
        method = url.path.rsplit("/", 1)[-1].removesuffix(".view")
        print(method, {k: v for k, v in q.items() if k not in "utsvcf"}, flush=True)
        trusted = q.get("u") == USER and q.get("t") == hashlib.md5((PASSWORD + q.get("s", "")).encode()).hexdigest()
        if not trusted:
            body = {"status": "failed", "error": {"code": 40, "message": "Wrong username or password"}}
        elif method == "getCoverArt":
            return self.reply(cover(q["id"]), "image/png")
        elif method == "stream":
            return self.reply(SILENCE, "audio/wav")
        else:
            body = {"status": "ok", "version": "1.16.1"} | answer(method, q)
        self.reply(json.dumps({"subsonic-response": body}).encode())


SILENCE = silence()
http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
