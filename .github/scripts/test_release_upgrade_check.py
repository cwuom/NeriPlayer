import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).parent))
import release_upgrade_check as upgrade  # noqa: E402


SCHEMA = """CREATE TABLE local_playlist (playlist_id INTEGER, name TEXT, display_position INTEGER);
CREATE TABLE track (identity_key TEXT, name TEXT);
CREATE TABLE playlist_member (playlist_id INTEGER, identity_key TEXT, display_position INTEGER);"""


def write_database(path, playlists):
    with sqlite3.connect(path) as database:
        database.executescript(SCHEMA)
        for number, (name, songs) in enumerate(playlists.items()):
            database.execute("INSERT INTO local_playlist VALUES (?, ?, ?)", (number, name, number))
            for position, song in enumerate(songs):
                database.execute("INSERT INTO track SELECT ?, ? WHERE NOT EXISTS (SELECT 1 FROM track WHERE name = ?)", (song, song, song))
                database.execute("INSERT INTO playlist_member VALUES (?, ?, ?)", (number, song, position))
    database.close()


class Phone:
    """Stands in for adb: each pull of the database returns the next state of the phone."""

    def __init__(self, *states):
        self.states, self.commands = list(states), []

    def __call__(self, command, check=True, timeout=60):
        words = [str(part) for part in command]
        self.commands.append(words)
        if words[1] == "pull" and words[2] == upgrade.DATABASE:
            Path(words[3]).unlink(missing_ok=True)
            write_database(words[3], self.states.pop(0) if len(self.states) > 1 else self.states[0])
        return ""


SEEDED = upgrade.seeded_songs()


class UpgradeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def update(self, phone, start=lambda name, *_: None):
        return upgrade.update(self.directory / "old.apk", self.directory / "new.apk", self.directory, 0, phone, start)

    def test_an_update_that_keeps_every_song_passes(self):
        phone = Phone(SEEDED)
        self.assertIsNone(self.update(phone))
        installs = [words[2:] for words in phone.commands if words[1] == "install"]
        self.assertEqual([[str(self.directory / "old.apk")], ["-r", str(self.directory / "new.apk")]], installs)

    def test_a_lost_or_moved_song_is_named(self):
        for songs in (["Song 1", "Song 2", "Song 3"], ["Song 3", "Song 1"], []):
            with self.subTest(songs):
                problem = self.update(Phone(SEEDED, {**SEEDED, "Upgrade check A": songs}))
                self.assertIn(f"Upgrade check A: ['Song 3', 'Song 1', 'Song 2'] became {songs}", problem)
                self.assertNotIn("Upgrade check B:", problem)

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
