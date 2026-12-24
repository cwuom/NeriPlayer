"""验证音乐服务器页面用的本机假服务器：python3 -I subsonic-test-server.py 18767，账号 neri / neri-test"""
import colorsys
import hashlib
import http.server
import io
import json
import struct
import sys
import time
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
GENRES = ["民谣", "Dream Pop", "电子", "City Pop", "后摇", "Jazz", "原声", "R&B"]
STATIONS = [{"id": f"st{i}", "name": n, "homePageUrl": "http://127.0.0.1/"} for i, n in enumerate(["深夜慢歌台", "Harbour FM", "雨天书店"])]

# 下面这些会被应用改掉，重启就恢复
STARRED = {s["id"] for s in SONGS[5::23]} | {"al3", "al10", "ar1", "ar4"}
RATINGS = {"so0": 4}
PLAYLISTS = {f"pl{i}": {"id": f"pl{i}", "name": n, "owner": owner, "public": i == 2, "coverArt": f"pl{i}", "songs": [s["id"] for s in SONGS[i * 40:i * 40 + 30]]}
             for i, (n, owner) in enumerate([("车上听", USER), ("Focus", USER), ("周末早晨", "别人")])}
QUEUE = {"entry": [s["id"] for s in SONGS[80:92]], "current": "so83", "position": 65000, "changedBy": "客厅电脑", "changed": "2026-12-24T08:00:00Z", "username": USER}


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


def song(song_id):
    """带上现在的喜欢和评分"""
    found = SONGS[int(song_id[2:])]
    return found | {"userRating": RATINGS.get(song_id, 0)} | ({"starred": "2026-12-01T00:00:00Z"} if song_id in STARRED else {})


def starred(items):
    return [x | {"starred": "2026-12-01T00:00:00Z"} for x in items if x["id"] in STARRED]


def playlist(item, whole=False):
    head = {k: v for k, v in item.items() if k != "songs"} | {"songCount": len(item["songs"]), "comment": ""}
    return head | {"entry": [song(i) for i in item["songs"]]} if whole else head


def change(method, q, many):
    """会改动服务器内容的请求，不是的话返回空"""
    if method in ("star", "unstar"):
        ids = {i for name in ("id", "albumId", "artistId") for i in many.get(name, [])}
        STARRED.update(ids) if method == "star" else STARRED.difference_update(ids)
        return {}
    if method == "setRating":
        RATINGS[q["id"]] = int(q["rating"])
        return {}
    if method == "createPlaylist":
        new = {"id": f"pl{time.time_ns()}", "name": q["name"], "owner": USER, "public": False, "coverArt": q["name"], "songs": many.get("songId", [])}
        PLAYLISTS[new["id"]] = new
        return {"playlist": playlist(new, whole=True)}
    if method == "updatePlaylist":
        item = PLAYLISTS[q["playlistId"]]
        item["name"] = q.get("name", item["name"])
        item["public"] = q.get("public", str(item["public"])).lower() == "true"
        gone = {int(i) for i in many.get("songIndexToRemove", [])}
        item["songs"] = [s for i, s in enumerate(item["songs"]) if i not in gone] + many.get("songIdToAdd", [])
        return {}
    if method == "deletePlaylist":
        PLAYLISTS.pop(q["id"], None)
        return {}
    if method == "savePlayQueue":
        QUEUE.update(entry=many.get("id", []), current=q.get("current", ""), position=int(q.get("position", 0)), changedBy="NeriPlayer")
        return {}
    if method == "startScan":
        return {"scanStatus": {"scanning": True, "count": len(SONGS)}}
    return None


def answer(method, q):
    page = slice(int(q.get("offset", 0)), int(q.get("offset", 0)) + int(q.get("size", 10)))
    if method == "getAlbumList2":
        orders = {"alphabeticalByName": sorted(ALBUMS, key=lambda a: a["name"]), "random": ALBUMS[::-7] + ALBUMS[1::3], "recent": ALBUMS[5:20], "frequent": ALBUMS[20:45], "highest": ALBUMS[3::9]}
        return {"albumList2": {"album": orders.get(q["type"], ALBUMS[::-1])[page]}}
    if method == "getArtists":
        return {"artists": {"index": [{"name": a[0], "artist": [{"id": f"ar{i}", "name": a, "albumCount": sum(x["artistId"] == f"ar{i}" for x in ALBUMS), "coverArt": f"ar{i}"}]} for i, a in enumerate(ARTISTS)]}}
    if method == "getArtist":
        i = int(q["id"][2:])
        return {"artist": {"id": q["id"], "name": ARTISTS[i], "coverArt": q["id"], "album": [a for a in ALBUMS if a["artistId"] == q["id"]]} | ({"starred": "2026-12-01T00:00:00Z"} if q["id"] in STARRED else {})}
    if method == "getAlbum":
        return {"album": ALBUMS[int(q["id"][2:])] | {"song": [song(s["id"]) for s in SONGS if s["albumId"] == q["id"]]} | ({"starred": "2026-12-01T00:00:00Z"} if q["id"] in STARRED else {})}
    if method == "getPlaylists":
        return {"playlists": {"playlist": [playlist(item) for item in PLAYLISTS.values()]}}
    if method == "getPlaylist":
        return {"playlist": playlist(PLAYLISTS[q["id"]], whole=True)}
    if method == "getStarred2":
        artists = [{"id": f"ar{i}", "name": a, "coverArt": f"ar{i}", "albumCount": 9} for i, a in enumerate(ARTISTS)]
        return {"starred2": {"song": [song(s["id"]) for s in starred(SONGS)], "album": starred(ALBUMS), "artist": starred(artists)}}
    if method == "getGenres":
        return {"genres": {"genre": [{"value": g, "songCount": len(SONGS[i::len(GENRES)]), "albumCount": 9} for i, g in enumerate(GENRES)]}}
    if method == "getSongsByGenre":
        start = int(q.get("offset", 0))
        return {"songsByGenre": {"song": SONGS[GENRES.index(q["genre"])::len(GENRES)][start:start + int(q.get("count", 10))]}}
    if method == "getInternetRadioStations":
        return {"internetRadioStations": {"internetRadioStation": [s | {"streamUrl": f"http://127.0.0.1:{sys.argv[1]}/radio/{s['id']}"} for s in STATIONS]}}
    if method in ("getSimilarSongs", "getSimilarSongs2"):
        return {"s" + method[4:]: {"song": SONGS[9::31][: int(q.get("count", 50))]}}
    if method == "getTopSongs":
        return {"topSongs": {"song": [s for s in SONGS if s["artist"] == q["artist"]][: int(q.get("count", 10))]}}
    if method == "getArtistInfo2":
        similar = [{"id": f"ar{i}", "name": a, "coverArt": f"ar{i}"} for i, a in enumerate(ARTISTS) if f"ar{i}" != q["id"]][:4]
        return {"artistInfo2": {"biography": "从海边小城出发的乐队，唱夜车、旧信和慢慢变凉的夏天。成员在同一间录音室里待了八年，几乎每张专辑都录在深夜。", "similarArtist": similar}}
    if method == "getPlayQueue":
        return {"playQueue": QUEUE | {"entry": [song(i) for i in QUEUE["entry"]]}} if QUEUE["entry"] else {}
    if method == "createShare":
        return {"shares": {"share": [{"id": "sh1", "url": f"http://127.0.0.1:{sys.argv[1]}/share/sh1"}]}}
    if method == "getOpenSubsonicExtensions":
        return {"openSubsonicExtensions": [{"name": "songLyrics", "versions": [1]}]}
    if method == "getRandomSongs":
        return {"randomSongs": {"song": SONGS[3::11][: int(q.get("size", 10))]}}
    if method == "getSong":
        return {"song": song(q["id"])}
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

    def radio(self):
        """一直响下去的电台，没有长度。内容是无声的"""
        self.send_response(200)
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header("Connection", "close")
        self.end_headers()
        try:
            for _ in range(20):
                self.wfile.write(QUIET_FRAME)
            while True:
                self.wfile.write(QUIET_FRAME * 10)
                time.sleep(0.26)
        except OSError:
            self.close_connection = True

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        q = dict(urllib.parse.parse_qsl(url.query, keep_blank_values=True))
        if url.path.startswith("/radio/"):
            return self.radio()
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
            changed = change(method, q, urllib.parse.parse_qs(url.query, keep_blank_values=True))
            body = {"status": "ok", "version": "1.16.1", "openSubsonic": True} | (answer(method, q) if changed is None else changed)
        self.reply(json.dumps({"subsonic-response": body}).encode())


SILENCE = silence()
# MPEG-1 第三层，128 kbps、44.1 kHz，解出来全是零
QUIET_FRAME = bytes([0xFF, 0xFB, 0x90, 0x64]) + bytes(413)
http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
