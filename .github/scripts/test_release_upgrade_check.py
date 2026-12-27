from contextlib import closing
import json
from pathlib import Path
import re
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import release_start_check  # noqa: E402
import release_upgrade_check as upgrade  # noqa: E402


SCHEMA = """CREATE TABLE local_playlist (playlist_id INTEGER, name TEXT, display_position INTEGER);
CREATE TABLE track (identity_key TEXT PRIMARY KEY, name TEXT, artist TEXT, duration_ms INTEGER, identity_id INTEGER,
    identity_album TEXT, identity_media_uri TEXT, durable_payload_json TEXT);
CREATE TABLE playlist_member (playlist_id INTEGER, identity_key TEXT, display_position INTEGER, added_at INTEGER,
    order_tie_break INTEGER, member_payload_json TEXT);"""


def payload(song):
    title, _, other = song.partition("#")
    return json.dumps({"id": int(other or title[-1]), "name": title, "artist": "Artist", "album": "Album", "durationMs": 1})


def write_database(path, playlists):
    """A song is its name, or its name and number when another song has the same name.

    "Song 1=Song 2" is a member with the key of the first song and the content of the second; without content after
    the sign the member cannot be read and only the track table knows the song.
    """
    with sqlite3.connect(path) as database:
        database.executescript(SCHEMA)
        for number, (name, songs) in enumerate(playlists.items()):
            database.execute("INSERT INTO local_playlist VALUES (?, ?, ?)", (number, name, number))
            for position, song in enumerate(songs):
                key, changed, content = song.partition("=")
                known = json.loads(payload(key))
                database.execute("INSERT OR IGNORE INTO track VALUES (?, ?, 'Artist', 1, ?, 'Album', NULL, ?)",
                                 (key, known["name"], known["id"], "null" if content == "gone" else payload(key)))
                stored = "{broken" if changed and content in ("", "gone") else payload(content or key)
                database.execute("INSERT INTO playlist_member VALUES (?, ?, ?, 0, ?, ?)", (number, key, position, position, stored))
    database.close()


class Phone:
    """Stands in for adb: each pull of the database returns the next state of the phone."""

    def __init__(self, *states, files=("neri_user_data.db",), broken=()):
        self.states, self.commands, self.files, self.broken = list(states), [], files, broken

    def __call__(self, command, check=True, timeout=60):
        words = [str(part) for part in command]
        self.commands.append(words)
        if words[1] == "shell" and words[2] == "ls":
            return "\n".join(self.files) + "\n"
        if words[1] == "pull" and words[2].rsplit("/", 1)[-1] in self.broken:
            if check:
                raise RuntimeError("adb failed with 1: remote read failed")
            return "adb: error"
        if words[1] == "pull" and words[2] == upgrade.DATABASE:
            self.leftover = Path(words[3] + "-wal").exists()
            Path(words[3]).unlink(missing_ok=True)
            write_database(words[3], self.states.pop(0) if len(self.states) > 1 else self.states[0])
        return ""


SEEDED = upgrade.seeded_songs()


class UpgradeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def update(self, phone, start=lambda name, *_: None, read=None, uncleared=False):
        """`read` says how many songs the app reports after a start; without an entry it reads all five."""
        def started(name, output, seconds):
            songs = (read or {}).get(name, 5)
            line = f"I NeriPlayer: LocalPlaylistRepo: Playlists loaded: 12 ms, roomEnabled=true, playlists=4, songs={songs}\n"
            earlier = (output / "log").read_text(encoding="utf-8") if (output / "log").exists() else ""
            text = f"{earlier}I NeriReleaseCheck: {name}\n" + (line if songs is not None else "")
            (output / f"{name}-log.txt").write_text(text, encoding="utf-8")
            if uncleared:
                (output / "log").write_text(text, encoding="utf-8")
            return start(name, output, seconds)

        return upgrade.update(self.directory / "old.apk", self.directory / "new.apk", self.directory, 0, phone, started)

    def test_an_update_that_keeps_every_song_passes(self):
        phone = Phone(SEEDED)
        self.assertIsNone(self.update(phone))
        installs = [words[2:] for words in phone.commands if words[1] == "install"]
        self.assertEqual([[str(self.directory / "old.apk")], ["-r", str(self.directory / "new.apk")]], installs)

    def test_a_lost_or_moved_song_is_named(self):
        for songs in (["Song 1", "Song 2", "Song 3"], ["Song 3", "Song 1"], []):
            with self.subTest(songs):
                problem = self.update(Phone(SEEDED, {**SEEDED, "Upgrade check A": songs}))
                self.assertIn("Upgrade check A: Song 3 (3, Artist, Album, 1 ms), Song 1 (1, ", problem)
                self.assertNotIn("Upgrade check B:", problem)

    def test_another_song_with_the_same_name_is_noticed(self):
        problem = self.update(Phone(SEEDED, {**SEEDED, "Upgrade check B": ["Song 2", "Song 4#77"]}))
        self.assertIn("became Song 2 (2, Artist, Album, 1 ms), Song 4 (77, Artist, Album, 1 ms)", problem)

    def test_the_content_of_a_member_counts_and_not_only_its_key(self):
        problem = self.update(Phone(SEEDED, {**SEEDED, "Upgrade check A": ["Song 3=Song 1", "Song 1=Song 3", "Song 2"]}))
        self.assertIn("became Song 1 (1, Artist, Album, 1 ms), Song 3 (3, ", problem)

    def test_a_member_without_content_is_read_from_its_track_like_the_app_does(self):
        self.assertIsNone(self.update(Phone(SEEDED, {**SEEDED, "Upgrade check B": ["Song 2=", "Song 4"]})))
        problem = self.update(Phone(SEEDED, {**SEEDED, "Upgrade check B": ["Song 2", "Song 4=gone"]}))
        self.assertTrue(problem.endswith("became Song 2 (2, Artist, Album, 1 ms)"), problem)

    def test_a_count_of_an_earlier_start_does_not_count(self):
        self.assertIn("did not say how many songs", self.update(Phone(SEEDED), read={"after-update-again": None}, uncleared=True))

    def test_an_old_version_that_fails_during_the_import_is_no_basis(self):
        with self.assertRaisesRegex(RuntimeError, "does not start"):
            self.update(Phone({}, SEEDED), lambda name, *_: "the app crashed" if name == "import" else None)

    def test_songs_that_the_app_can_no_longer_read_are_a_problem_although_the_database_still_has_them(self):
        self.assertIn("reads 2 songs, before the update it read 5", self.update(Phone(SEEDED), read={"after-update-again": 2}))
        self.assertIn("did not say how many songs", self.update(Phone(SEEDED), read={"after-update-again": None}))
        with self.assertRaisesRegex(RuntimeError, "did not say how many songs"):
            self.update(Phone(SEEDED), read={"old-version": None})

    def test_the_app_still_writes_the_line_that_tells_how_many_songs_it_read(self):
        source = Path(__file__).parents[2] / ("modules/local/src/main/java/moe/ouom/neriplayer/data/local/playlist/"
                                              "persistence/LocalPlaylistBootstrap.kt")
        written = source.read_text(encoding="utf-8").replace('" +\n                "', "")
        self.assertRegex(re.sub(r"\$\{[^}]*\}+", "7", written), upgrade.SONGS_READ)

    def test_the_app_still_stores_songs_the_way_this_check_reads_them(self):
        root = Path(__file__).parents[2]
        song = (root / "modules/model/src/main/java/moe/ouom/neriplayer/data/model/SongItem.kt").read_text(encoding="utf-8")
        for field in upgrade.SONG_FIELDS:
            self.assertRegex(song, rf"\bval {field}:")
        schemas = root.glob("modules/database/schemas/*UserData*/*.json")
        newest = max(schemas, key=lambda path: int(path.stem))
        with closing(sqlite3.connect(":memory:")) as database:
            for entity in json.loads(newest.read_text(encoding="utf-8"))["database"]["entities"]:
                database.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
            self.assertEqual([], database.execute(upgrade.ORDER).fetchall())

    def test_a_write_ahead_log_that_cannot_be_copied_stops_the_check(self):
        with self.assertRaisesRegex(RuntimeError, "remote read failed"):
            self.update(Phone(SEEDED, files=("neri_user_data.db", "neri_user_data.db-wal"), broken=("neri_user_data.db-wal",)))
        phone = Phone(SEEDED)
        self.assertIsNone(self.update(phone))
        self.assertFalse(any(words[-2].endswith("-wal") for words in phone.commands if words[1] == "pull"))

    def test_the_log_of_an_earlier_copy_is_not_mixed_with_a_new_one(self):
        (self.directory / "before-update.db-wal").write_bytes(b"old")
        phone = Phone(SEEDED)
        upgrade.read_playlists("before-update", self.directory, phone)
        self.assertFalse(phone.leftover)

    def test_packages_with_the_same_name_are_signed_into_different_files(self):
        home = self.directory / "sdk"
        (home / "build-tools/35.0.0").mkdir(parents=True)
        (home / "build-tools/35.0.0/apksigner").touch()

        def tool(command, *_, **__):
            out = Path(command[command.index("--out") + 1] if "--out" in command else command[command.index("-keystore") + 1])
            out.touch()

        with patch.object(release_start_check, "run", tool):
            signed = [release_start_check.sign(self.directory / part / "app-release.apk", self.directory, home) for part in ("old", "new")]
        self.assertEqual(2, len(set(signed)))

    def test_a_crash_after_the_update_is_the_problem(self):
        for crashing in ("after-update", "after-update-again"):
            with self.subTest(crashing):
                self.assertEqual("the app crashed", self.update(
                    Phone(SEEDED), lambda name, *_: "the app crashed" if name == crashing else None))

    def test_a_late_import_gets_two_more_starts(self):
        starts = []
        self.assertIsNone(self.update(Phone({}, {}, SEEDED), lambda name, *_: starts.append(name)))
        self.assertEqual(["old-version", "import", "import", "after-update", "after-update-again"], starts)

    def test_an_old_version_without_the_playlists_proves_nothing_and_fails(self):
        with self.assertRaisesRegex(RuntimeError, "did not import the playlists"):
            self.update(Phone({"Upgrade check A": []}))
        with self.assertRaisesRegex(RuntimeError, "does not start"):
            self.update(Phone(SEEDED), lambda *_: "the app crashed")

    def test_the_seed_belongs_to_the_app(self):
        phone = Phone(SEEDED)
        upgrade.put_seed(self.directory, phone)
        written = json.loads((self.directory / "local_playlists.json").read_text(encoding="utf-8"))
        self.assertEqual(["Upgrade check A", "Upgrade check B"], [playlist["name"] for playlist in written])
        self.assertIn("chown -R $owner", phone.commands[-1][2])


if __name__ == "__main__":
    unittest.main()
