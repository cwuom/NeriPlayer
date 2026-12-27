"""Update the last published release to this build on the connected emulator and compare the playlists.

A clean installation says nothing about an update: the database, settings and files were written by the version
people have now. Both packages are signed with one throwaway key. The old version imports two known playlists,
then the new one is installed over it and has to start, still hold every song in the same order, and say in its
own log that it could read as many songs as the old version did.
"""

import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import re
import sqlite3
import sys
import tempfile

from release_start_check import LOG_MARK, PACKAGE, choose_apk, run, save_evidence, sign, start_once


DATA = f"/data/data/{PACKAGE}"
DATABASES = f"{DATA}/databases"
DATABASE = f"{DATABASES}/neri_user_data.db"
STAGED = "/data/local/tmp/local_playlists.json"
# 应用自己解码后数出来的歌曲数；数据库里还有、应用却读不出来的歌不在里面
SONGS_READ = re.compile(r"Playlists loaded: .*\bsongs=(\d+)")
# 和应用的 LocalPlaylistRoomMapper.toDomain 一样的顺序
ORDER = """SELECT playlist.playlist_id, playlist.name, member.member_payload_json, track.durable_payload_json
FROM local_playlist AS playlist
JOIN playlist_member AS member ON member.playlist_id = playlist.playlist_id
LEFT JOIN track ON track.identity_key = member.identity_key
ORDER BY playlist.display_position, playlist.playlist_id, member.display_position, member.added_at DESC,
    member.order_tie_break, member.identity_key"""
SONG_FIELDS = ("name", "id", "artist", "album", "mediaUri", "durationMs")


def song(number: int) -> dict:
    return {"id": 9_000 + number, "name": f"Song {number}", "artist": "Upgrade check", "album": "Netease Album",
            "albumId": 9_100, "durationMs": 180_000 + number, "coverUrl": None}


# 顺序故意不是编号顺序，被重新排过就能看出来
SEED = [
    {"id": 1_700_000_000_001, "name": "Upgrade check A", "songs": [song(3), song(1), song(2)],
     "modifiedAt": 1_700_000_000_001, "songOrderVersion": 1},
    {"id": 1_700_000_000_002, "name": "Upgrade check B", "songs": [song(2), song(4)],
     "modifiedAt": 1_700_000_000_002, "songOrderVersion": 1},
]


def seeded_songs() -> dict[str, list[str]]:
    """Return the names of the songs; an import may well store the rest in its own way."""
    return {playlist["name"]: [entry["name"] for entry in playlist["songs"]] for playlist in SEED}


def put_seed(directory: Path, adb=run) -> None:
    """Write the playlist file of an old installation; the app imports it on its first start."""
    source = directory / "local_playlists.json"
    source.write_text(json.dumps(SEED), encoding="utf-8")
    adb(["adb", "push", source, STAGED])
    # 文件要归应用所有，否则应用读不到
    adb(["adb", "shell", f"owner=$(stat -c %u:%g {DATA}) && mkdir -p {DATA}/files && cp {STAGED} {DATA}/files/ "
                         f"&& chown -R $owner {DATA}/files && restorecon -R {DATA}/files"])


def stored_song(*payloads: str | None) -> tuple | None:
    """Return the song that the app shows: what the member holds, and only if that cannot be read what its track holds."""
    for payload in payloads:
        try:
            song = json.loads(payload or "null")
        except ValueError:
            continue
        if isinstance(song, dict):
            return tuple(song.get(field) for field in SONG_FIELDS)
    return None


def read_playlists(name: str, output: Path, adb=run) -> dict[tuple, list[tuple]]:
    """Copy the database of the stopped app; return the songs of the seeded playlists in their order."""
    adb(["adb", "shell", "am", "force-stop", PACKAGE])
    present = adb(["adb", "shell", "ls", DATABASES]).split()
    copy = output / f"{name}.db"
    parts = ("", "-wal", "-journal")
    # 上一次拷贝留下的日志不能和新的数据库混在一起
    for suffix in parts:
        Path(f"{copy}{suffix}").unlink(missing_ok=True)
    for suffix in parts:
        # 最近的改动可能还在日志文件里；它存在却拷不下来时要停下，否则读到的是旧内容
        if not suffix or Path(DATABASE + suffix).name in present:
            adb(["adb", "pull", DATABASE + suffix, f"{copy}{suffix}"])
    with closing(sqlite3.connect(copy)) as database:
        rows = database.execute(ORDER).fetchall()
    found = {}
    for playlist, title, *payloads in rows:
        # 两处都读不出来的歌应用会跳过，这里也不算
        if title in seeded_songs() and (entry := stored_song(*payloads)):
            found.setdefault((playlist, title), []).append(entry)
    return found


def songs_read(name: str, output: Path) -> int | None:
    """Return how many songs the app could read at its start with this name."""
    log = (output / f"{name}-log.txt").read_text(encoding="utf-8", errors="replace")
    marks = list(re.finditer(rf"\b{LOG_MARK}\s*: {re.escape(name)}\s*$", log, re.MULTILINE))
    counts = SONGS_READ.findall(log, marks[-1].end()) if marks else []
    return int(counts[-1]) if counts else None


def wait_for_import(output: Path, seconds: int, adb=run, start=start_once) -> tuple[dict, int]:
    """Return the playlists and the number of songs that the old version read; it imports the file after its first screen."""
    found, name = {}, "old-version"
    for attempt in range(3):
        found = read_playlists("before-update", output, adb)
        if {title: [columns[0] for columns in songs] for (_, title), songs in found.items()} == seeded_songs():
            count = songs_read(name, output)
            if count is None:
                raise RuntimeError("the old version did not say how many songs it read, so nothing can be compared")
            return found, count
        if attempt < 2:
            name = "import"
            if start(name, output, seconds):
                raise RuntimeError("the published release does not start on this emulator after the import")
    raise RuntimeError(f"the old version did not import the playlists, so nothing can be compared: {found}")


def described(songs: list[tuple] | None) -> str:
    return ", ".join(f"{name} ({number}, {artist}, {album}, {f'{address}, ' if address else ''}{duration} ms)"
                     for name, number, artist, album, address, duration in songs or ()) or "nothing"


def playlist_problem(before: dict, after: dict) -> str | None:
    # 按歌单编号和歌曲身份比，换成同名的另一首也看得出来
    changed = [f"{key[1]}: {described(before.get(key))} became {described(after.get(key))}"
               for key in sorted({*before, *after}) if after.get(key) != before.get(key)]
    return "the update changed the playlists: " + "; ".join(changed) if changed else None


def reading_problem(before: int, after: int | None) -> str | None:
    if after is None:
        return "the app did not say how many songs it read, so nobody knows whether it still can"
    return f"the updated app reads {after} songs, before the update it read {before}" if after != before else None


def update(old: Path, new: Path, output: Path, seconds: int, adb=run, start=start_once) -> str | None:
    """Return what went wrong, or None."""
    adb(["adb", "uninstall", PACKAGE], False)
    # 启动时的那行日志要留到检查的时候，默认的缓冲区可能装不下
    adb(["adb", "logcat", "-G", "16M"], False)
    adb(["adb", "install", old], timeout=300)
    put_seed(old.parent, adb)
    if start("old-version", output, seconds):
        raise RuntimeError("the published release does not start on this emulator")
    before, count = wait_for_import(output, seconds, adb, start)
    adb(["adb", "install", "-r", new], timeout=300)
    # 第一次启动做迁移，第二次读迁移后的数据
    return start("after-update", output, seconds) or start("after-update-again", output, seconds) \
        or playlist_problem(before, read_playlists("after-update", output, adb)) \
        or reading_problem(count, songs_read("after-update-again", output))


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous-dir", type=Path, required=True, help="APKs of the last published release")
    parser.add_argument("--apk-dir", type=Path, required=True, help="APKs of this build")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--seconds", type=int, default=20, help="how long the app has to stay up after a start")
    arguments = parser.parse_args(argv)
    output = arguments.output
    output.mkdir(parents=True, exist_ok=True)
    supported = run(["adb", "shell", "getprop", "ro.product.cpu.abilist"]).strip().split(",")
    previous = choose_apk(list(arguments.previous_dir.rglob("*.apk")), supported)
    current = choose_apk(list(arguments.apk_dir.rglob("*.apk")), supported)
    print(f"Updating {previous.name} to {current.name}", flush=True)
    run(["adb", "root"])
    run(["adb", "wait-for-device"])
    with tempfile.TemporaryDirectory() as temporary:
        directory, android_home = Path(temporary), Path(os.environ["ANDROID_HOME"])
        old, new = (sign(apk, directory, android_home) for apk in (previous, current))
        try:
            problem = update(old, new, output, arguments.seconds)
        except (RuntimeError, sqlite3.Error) as error:
            save_evidence("update", output)
            problem = str(error)
    if problem:
        text = problem.strip().replace("%", "%25").replace("\r", "").replace("\n", "%0A")
        print(f"::error title=Update from {previous.name}::{text}", flush=True)
        return 1
    print(f"{current.name} started on the data of {previous.name} and kept and read every song", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
