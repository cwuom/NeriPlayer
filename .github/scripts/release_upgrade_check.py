"""Update the last published release to this build on the connected emulator and compare the playlists.

A clean installation says nothing about an update: the database, settings and files were written by the version
people have now. Both packages are signed with one throwaway key. The old version imports two known playlists,
then the new one is installed over it and has to start and still hold every song in the same order.
"""

import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile

from release_start_check import PACKAGE, choose_apk, run, save_evidence, sign, start_once


DATA = f"/data/data/{PACKAGE}"
DATABASE = f"{DATA}/databases/neri_user_data.db"
STAGED = "/data/local/tmp/local_playlists.json"
ORDER = """SELECT playlist.name, track.name FROM local_playlist AS playlist
JOIN playlist_member AS member ON member.playlist_id = playlist.playlist_id
JOIN track ON track.identity_key = member.identity_key
ORDER BY playlist.display_position, playlist.playlist_id, member.display_position"""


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
    return {playlist["name"]: [entry["name"] for entry in playlist["songs"]] for playlist in SEED}


def put_seed(directory: Path, adb=run) -> None:
    """Write the playlist file of an old installation; the app imports it on its first start."""
    source = directory / "local_playlists.json"
    source.write_text(json.dumps(SEED), encoding="utf-8")
    adb(["adb", "push", source, STAGED])
    # 文件要归应用所有，否则应用读不到
    adb(["adb", "shell", f"owner=$(stat -c %u:%g {DATA}) && mkdir -p {DATA}/files && cp {STAGED} {DATA}/files/ "
                         f"&& chown -R $owner {DATA}/files && restorecon -R {DATA}/files"])


def read_playlists(name: str, output: Path, adb=run) -> dict[str, list[str]]:
    """Copy the database of the stopped app and return the songs of the seeded playlists in their order."""
    adb(["adb", "shell", "am", "force-stop", PACKAGE])
    copy = output / f"{name}.db"
    for suffix in ("", "-wal"):
        adb(["adb", "pull", DATABASE + suffix, f"{copy}{suffix}"], not suffix)
    with closing(sqlite3.connect(copy)) as database:
        rows = database.execute(ORDER).fetchall()
    found = {playlist["name"]: [] for playlist in SEED}
    for playlist, track in rows:
        if playlist in found:
            found[playlist].append(track)
    return found


def wait_for_import(output: Path, seconds: int, adb=run, start=start_once) -> dict[str, list[str]]:
    """The old version imports the file some time after its first screen."""
    found = {}
    for attempt in range(3):
        found = read_playlists("before-update", output, adb)
        if found == seeded_songs():
            return found
        if attempt < 2:
            start("import", output, seconds)
    raise RuntimeError(f"the old version did not import the playlists, so nothing can be compared: {found}")


def playlist_problem(before: dict, after: dict) -> str | None:
    changed = [f"{name}: {songs} became {after.get(name)}" for name, songs in before.items() if after.get(name) != songs]
    return "the update changed the playlists: " + "; ".join(changed) if changed else None


def update(old: Path, new: Path, output: Path, seconds: int, adb=run, start=start_once) -> str | None:
    """Return what went wrong, or None."""
    adb(["adb", "uninstall", PACKAGE], False)
    adb(["adb", "install", old], timeout=300)
    put_seed(old.parent, adb)
    if start("old-version", output, seconds):
        raise RuntimeError("the published release does not start on this emulator")
    before = wait_for_import(output, seconds, adb, start)
    adb(["adb", "install", "-r", new], timeout=300)
    # 第一次启动做迁移，第二次读迁移后的数据
    return start("after-update", output, seconds) or start("after-update-again", output, seconds) \
        or playlist_problem(before, read_playlists("after-update", output, adb))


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
        except RuntimeError as error:
            save_evidence("update", output)
            problem = str(error)
    if problem:
        text = problem.strip().replace("%", "%25").replace("\r", "").replace("\n", "%0A")
        print(f"::error title=Update from {previous.name}::{text}", flush=True)
        return 1
    print(f"{current.name} started on the data of {previous.name} and kept every playlist", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
