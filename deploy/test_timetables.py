import base64
import contextlib
import gzip
import hashlib
import http.server
import io
import json
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import unittest
import zlib
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT / "timetables"))

import boards
import build
import columns
import convert
import pages
import workbook

MAP = {
    "lines": [["tram", "市電", "本線"], ["branch", "市電", "支線"], ["coast", "海岸鉄道", "海岸線"],
              ["loop", "環状鉄道", "環状線"], ["asakusa", "都営", "浅草線"]],
    "stations": [["a", "一番町"], ["b", "二番町・役場前"], ["c", "三ヶ町"], ["d", "四番町"],
                 ["x", "浜駅"], ["y", "岬"], ["z", "港"],
                 ["p", "東"], ["q", "南"], ["r", "西"], ["s", "北"],
                 ["m", "押上"], ["n", "本所吾妻橋"], ["o", "浅草"]],
    "hops": [["tram", "a", "b"], ["tram", "c", "b"], ["branch", "b", "d"], ["coast", "x", "y"], ["coast", "y", "z"],
             ["loop", "p", "q"], ["loop", "q", "r"], ["loop", "r", "s"], ["loop", "s", "p"],
             ["asakusa", "m", "n"], ["asakusa", "n", "o"]],
}
BY = "https://creativecommons.org/licenses/by/4.0/"
TRAM = {"key": "tram", "operator": "市電", "url": "https://example.invalid/tram", "credit": "市交通局", "title": "市電 時刻表",
        "license": BY, "page": "https://example.invalid/open", "terms": "https://example.invalid/terms/tram",
        "homepage": "https://example.invalid/home"}
COAST = {**TRAM, "key": "coast", "operator": "海岸鉄道", "url": "https://example.invalid/coast", "credit": "海岸鉄道株式会社",
         "title": "海岸線", "terms": "https://example.invalid/terms/coast"}
del COAST["homepage"]
NOW = datetime(2026, 12, 22, 19, 0, 5, tzinfo=timezone.utc)
START, END = "20261221", "20270110"


def table(*rows):
    return "\ufeff" + "\r\n".join(rows) + "\r\n"


def gtfs(path, trips, stops, route="普通", services=None, end=END, without=()):
    services = services or {"平日": "1,1,1,1,1,0,0", "休日": "0,0,0,0,0,1,1"}
    calls = []
    for trip, (_, _, times) in trips.items():
        for number, (stop, time, *rest) in enumerate(times, 1):
            calls.append(",".join([trip, time, time, stop, str(number)] + (rest or ["0", "0", ""])))
    files = {
        "feed_info": table("feed_start_date,feed_end_date", f"{START},{end}"),
        "calendar": table("service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date",
                          *(f"{key},{week},{START},{end}" for key, week in services.items())),
        "calendar_dates": table("service_id,date,exception_type", "平日,20270101,2", "休日,20270101,1"),
        "stops": table("stop_id,stop_name", *(f"{key},{name}" for key, name in stops.items())),
        "routes": table("route_id,route_short_name,route_long_name", f"1,,{route}"),
        "trips": table("route_id,service_id,trip_id,trip_headsign",
                       *(f"1,{service},{trip},{head}" for trip, (service, head, _) in trips.items())),
        "stop_times": table("trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type,drop_off_type,"
                            "stop_headsign", *reversed(calls)),
    }
    with ZipFile(path, "w", ZIP_DEFLATED) as archive:
        for name, text in files.items():
            if name not in without:
                archive.writestr(name + ".txt", text)


TRAM_STOPS = {"1": "一番町(本線)", "2": "役場前", "3": "三ケ町停留場", "4": "四番町"}
TRAM_TRIPS = {
    "w1": ("平日", "四番町(支線)", [("1", "08:00:00"), ("2", "08:03:00"), ("4", "08:05:00")]),
    "w2": ("平日", "三ヶ町（役場前 経由）", [("1", "23:58:00"), ("2", "24:01:00"), ("3", "24:04:00")]),
    "h1": ("休日", "三ヶ町", [("1", "09:00:00"), ("3", "09:06:00")]),
}
COAST_STOPS = {"1": "浜", "2": "岬", "3": "港駅"}
COAST_TRIPS = {
    "1": ("平日", "港", [("1", "07:00:00"), ("2", "07:05:00"), ("3", "07:09:00")]),
    "2": ("休日", "浜", [("3", "10:00:00"), ("2", "10:04:00"), ("1", "10:09:00")]),
}

DEPARTURES = """
    SELECT s.code,l.code,time,text,n.code,(SELECT text FROM labels WHERE id=kind),number,owner
    FROM departures d JOIN codes s ON s.id=station JOIN codes l ON l.id=line JOIN codes n ON n.id=next
    JOIN labels x ON x.id=label JOIN trains t ON t.id=train
    WHERE service IN (SELECT service FROM days WHERE day=?) ORDER BY time,s.code"""


class Fixture(unittest.TestCase):
    def setUp(self):
        holder = tempfile.TemporaryDirectory()
        self.addCleanup(holder.cleanup)
        self.base = Path(holder.name)
        self.state = self.base / "state"
        self.state.mkdir()
        self.sources = {}
        self.unlicensed = set()

    def converted(self, config, *args, **options):
        path = self.base / "feed.zip"
        gtfs(path, *args, **options)
        feed = convert.Feed(path, config, MAP)
        target = self.base / "part.sqlite"
        target.unlink(missing_ok=True)
        convert.convert(feed, target)
        db = sqlite3.connect(target)
        self.addCleanup(db.close)
        return feed, db

    def serve(self, key, *args, **options):
        path = self.base / f"{key}.zip"
        gtfs(path, *args, **options)
        self.sources[key] = path

    def fetch(self, url, target, post=None):
        path = self.sources[post["upload_file"] if post else url.rsplit("/", 1)[1]]
        if path is None:
            raise OSError("offline")
        shutil.copy(path, target)

    def confirm(self, page, target, licence):
        self.assertEqual(licence, BY)
        if page.rsplit("/", 1)[1] in self.unlicensed:
            raise ValueError("licence not stated")

    def run_builder(self, *feeds, now=NOW):
        builder = build.Builder(self.state, MAP, list(feeds), self.fetch, self.confirm, lambda: now)
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()) as errors:
            try:
                builder.run()
            finally:
                self.errors = errors.getvalue()
        return self.manifest()

    def manifest(self):
        return json.loads((self.state / "current.json").read_text(encoding="utf-8"))

    def database(self, version):
        path = self.base / f"{version}.sqlite"
        path.write_bytes(gzip.decompress((self.state / f"{version}.sqlite.gz").read_bytes()))
        db = sqlite3.connect(path)
        self.addCleanup(db.close)
        return db


class ConvertTest(Fixture):
    def test_a_destination_is_only_the_name(self):
        self.assertEqual([convert.heading(text) for text in ("四番町(支線)", "琴電琴平 行き", "いの（朝倉 経由）", "行き先")],
                         ["四番町", "琴電琴平", "いの（朝倉 経由）", "行き先"])

    def test_departures_follow_the_map(self):
        feed, db = self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS)
        self.assertEqual(db.execute(DEPARTURES, ("2026-12-22",)).fetchall(), [
            ("a", "tram", 28800, "四番町", "b", None, None, None),
            ("b", "branch", 28980, "四番町", "d", None, None, None),
            ("a", "tram", 86280, "三ヶ町（役場前 経由）", "b", None, None, None),
            ("b", "tram", 86460, "三ヶ町（役場前 経由）", "c", None, None, None),
        ])
        convert.compare(feed, db)

    def test_a_station_run_through_is_filled_in_but_not_boarded(self):
        feed, db = self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS, route="快速 うみ")
        self.assertEqual(db.execute(DEPARTURES, ("2026-12-26",)).fetchall(),
                         [("a", "tram", 32400, "三ヶ町", "b", "快速", None, None)])
        self.assertEqual(db.execute("""SELECT hops,depart,arrive FROM reach_legs JOIN reach_paths p ON p.id=path
                                       WHERE depart=32400""").fetchall(), [("tram|a|b,tram|c|b", 32400, 32760)])
        self.assertNotIn(("tram", "b", "a"), db.execute("SELECT line,a,b FROM runs").fetchall())

    def test_a_tram_that_calls_twice_at_one_station_keeps_both_calls(self):
        trips = {"1": ("平日", "四番町", [("1", "08:00:00"), ("2", "08:03:00"), ("2", "08:04:00"), ("4", "08:06:00")])}
        feed, db = self.converted(TRAM, trips, TRAM_STOPS)
        self.assertEqual([row[:5] for row in db.execute(DEPARTURES, ("2026-12-22",))], [
            ("a", "tram", 28800, "四番町", "b"), ("b", "tram", 28980, "四番町", "b"),
            ("b", "branch", 29040, "四番町", "d")])
        convert.compare(feed, db)

    def test_toei_kind_number_and_owner(self):
        stops = {"1": "押上", "2": "本所吾妻橋", "3": "浅草"}
        trips = {
            "100805K0": ("平日", "西馬込", [("1", "08:00:00"), ("2", "08:01:00", "1", "1", ""), ("3", "08:03:00")]),
            "100911TA": ("平日", "西馬込", [("1", "09:00:00"), ("2", "09:02:00"), ("3", "09:04:00")]),
            "100911Z0": ("平日", "西馬込", [("1", "10:00:00"), ("3", "10:04:00", "1", "0", "")]),
        }
        feed, db = self.converted({**TRAM, "operator": "都営"}, trips, stops)
        rows = db.execute(DEPARTURES, ("2026-12-22",)).fetchall()
        self.assertEqual([(row[0], *row[5:]) for row in rows], [
            ("m", "エアポート快特", "05K", "京成"), ("m", None, "11T", "都営"), ("n", None, "11T", "都営"),
            ("m", "エアポート快特", None, None)])
        convert.compare(feed, db)

    def test_withdrawn_days_and_an_earlier_end_only_remove_days(self):
        config = {**TRAM, "until": "2027-01-05", "withdrawn": [{"from": "2026-12-29", "to": "2027-01-03"}]}
        feed, db = self.converted(config, TRAM_TRIPS, TRAM_STOPS)
        days = [row[0] for row in db.execute("SELECT DISTINCT day FROM days ORDER BY 1")]
        self.assertEqual(days, ["2026-12-21", "2026-12-22", "2026-12-23", "2026-12-24", "2026-12-25", "2026-12-26",
                                "2026-12-27", "2026-12-28", "2027-01-04", "2027-01-05"])
        self.assertEqual(db.execute("SELECT start,end FROM sources").fetchone(), ("20261221", "20270105"))
        self.assertEqual(db.execute("SELECT count(*) FROM departures").fetchone(), (5,))
        convert.compare(feed, db)

    def test_calendar_dates_override_the_week(self):
        _, db = self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS)
        self.assertEqual(len(db.execute(DEPARTURES, ("2027-01-01",)).fetchall()), 1)

    def test_unusable_feeds_are_refused(self):
        loop = {**TRAM, "operator": "環状鉄道"}
        two = {"1": ("平日", "西", [("1", "08:00:00"), ("2", "08:03:00")])}
        with self.assertRaisesRegex(ValueError, "ambiguous path"):
            self.converted(loop, two, {"1": "東", "2": "西"})
        with self.assertRaisesRegex(ValueError, "unknown station 五番町"):
            self.converted(TRAM, TRAM_TRIPS, {**TRAM_STOPS, "4": "五番町"})
        with self.assertRaisesRegex(ValueError, "missing stop_times"):
            self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS, without=["stop_times"])
        with self.assertRaisesRegex(ValueError, "no service days"):
            self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS, without=["calendar", "calendar_dates"])
        with self.assertRaisesRegex(ValueError, "missing time"):
            self.converted(TRAM, {"1": ("平日", "", [("1", "08:00:00"), ("2", ""), ("3", "08:09:00")])}, TRAM_STOPS)
        with self.assertRaisesRegex(ValueError, "time goes back"):
            self.converted(TRAM, {"1": ("平日", "", [("1", "08:00:00"), ("2", "07:59:00")])}, TRAM_STOPS)
        with self.assertRaisesRegex(ValueError, "feed period"):
            self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS, end="99991231")
        with mock.patch.object(convert, "UNPACKED_LIMIT", 100), self.assertRaisesRegex(ValueError, "too large"):
            self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS)

    def test_compare_finds_a_missing_an_added_and_a_moved_departure(self):
        for change in ("DELETE FROM departures WHERE time=28980", "UPDATE departures SET time=time+60 WHERE time=28980",
                       "INSERT INTO departures SELECT station,line,service,time+1,label,next,kind,train FROM departures",
                       "DELETE FROM days WHERE day='2027-01-04'",
                       "UPDATE days SET service=3-service WHERE day='2027-01-04'"):
            with self.subTest(change):
                feed, db = self.converted(TRAM, TRAM_TRIPS, TRAM_STOPS)
                db.execute(change)
                with self.assertRaises(ValueError):
                    convert.compare(feed, db)


class BuildTest(Fixture):
    def setUp(self):
        super().setUp()
        self.serve("tram", TRAM_TRIPS, TRAM_STOPS)
        self.serve("coast", COAST_TRIPS, COAST_STOPS)

    def test_publishes_one_file_for_every_operator(self):
        manifest = self.run_builder(TRAM, COAST)
        content = gzip.decompress((self.state / f"{manifest['version']}.sqlite.gz").read_bytes())
        self.assertEqual(list(manifest), ["schema", "version", "sha256", "bytes", "sources"])
        self.assertEqual(manifest["schema"], 1)
        self.assertRegex(manifest["version"], "^[0-9a-f]{16}$")
        self.assertEqual(manifest["sha256"], hashlib.sha256(content).hexdigest())
        self.assertEqual(manifest["bytes"], len(content))
        self.assertEqual(manifest["sources"][1], {
            "operator": "海岸鉄道", "credit": "海岸鉄道株式会社", "license": BY,
            "start": START, "end": END, "fetchedAt": "2026-12-22T19:00:05Z", "title": "海岸線",
            "page": "https://example.invalid/open", "homepage": None})
        self.assertEqual(manifest["sources"][0]["homepage"], "https://example.invalid/home")
        db = self.database(manifest["version"])
        self.assertEqual(db.execute("SELECT * FROM sources ORDER BY operator DESC").fetchall(), [
            ("海岸鉄道", "海岸鉄道株式会社", BY, START, END, "海岸線", TRAM["page"], None),
            ("市電", "市交通局", BY, START, END, "市電 時刻表", TRAM["page"], TRAM["homepage"])])
        self.assertEqual(sorted(path.name for path in self.state.iterdir()),
                         sorted([f"{manifest['version']}.sqlite.gz", f"{manifest['version']}.reach.gz", "current.json", "raw"]))

    def test_the_reach_file_says_the_same_as_the_database(self):
        version = self.run_builder(TRAM, COAST)["version"]
        db = self.database(version)
        rows = [line.split("\t") for line in
                gzip.decompress((self.state / f"{version}.reach.gz").read_bytes()).decode().splitlines()]
        kinds = [row[0] for row in rows]
        self.assertEqual(list(dict.fromkeys(kinds)), ["source", "line", "day", "node", "path", "leg"])
        found = {kind: [tuple(row[1:]) for row in rows if row[0] == kind] for kind in kinds}
        self.assertEqual([row[0] for row in found["source"]], ["市交通局", "海岸鉄道株式会社"])
        self.assertEqual(dict(found["line"])["coast"], "1")
        self.assertEqual(dict(found["line"])["tram"], "0")
        for kind, query in {
            "day": "SELECT day,service FROM days",
            "node": "SELECT station,line,stop FROM reach_nodes",
            "path": "SELECT a,b,hops FROM reach_paths",
            "leg": "SELECT depart,arrive,train,path,service,board,exit FROM reach_legs",
        }.items():
            self.assertEqual(sorted(found[kind]), sorted(tuple(map(str, row)) for row in db.execute(query)), kind)
        for table, kind in (("reach_nodes", "node"), ("reach_paths", "path")):
            self.assertEqual([number for number, in db.execute(f"SELECT id FROM {table} ORDER BY id")],
                             list(range(len(found[kind]))))
        departures = [int(row[0]) for row in found["leg"]]
        self.assertEqual(departures, sorted(departures))

    def test_a_missing_reach_file_is_written_again(self):
        path = self.state / f"{self.run_builder(TRAM, COAST)['version']}.reach.gz"
        content = path.read_bytes()
        path.unlink()
        self.run_builder(TRAM, COAST)
        self.assertEqual(path.read_bytes(), content)

    def test_operators_never_share_a_service_or_a_train(self):
        db = self.database(self.run_builder(TRAM, COAST)["version"])
        owners = {line: owner for line, owner, _ in MAP["lines"]}
        for column in ("service", "train"):
            seen = {}
            for number, line in db.execute(f"SELECT DISTINCT {column},code FROM departures JOIN codes ON id=line"):
                seen.setdefault(number, set()).add(owners[line])
            self.assertEqual(sorted(map(len, seen.values())), [1] * len(seen))
            self.assertEqual(set().union(*seen.values()), {"市電", "海岸鉄道"})
        self.assertEqual(db.execute("SELECT count(*) FROM days WHERE day='2026-12-22'").fetchone(), (2,))

    def test_the_same_content_keeps_its_version(self):
        first = self.run_builder(TRAM, COAST)
        later = self.run_builder(TRAM, COAST, now=NOW + timedelta(days=7))
        self.assertEqual(later["version"], first["version"])
        self.assertEqual(later["sources"][0]["fetchedAt"], "2026-12-29T19:00:05Z")
        script = ("import sys,json,sqlite3;from pathlib import Path;sys.path.insert(0,sys.argv[1]);import convert;"
                  "f=convert.Feed(sys.argv[2],json.loads(sys.argv[3]),json.loads(sys.argv[4]));"
                  "p=Path(sys.argv[5]);convert.convert(f,p);convert.merge([p],Path(sys.argv[6]))")
        found = set()
        for seed in ("1", "2", "3"):
            part, merged = self.base / f"p{seed}", self.base / f"m{seed}"
            subprocess.run([sys.executable, "-B", "-c", script, ROOT / "timetables", self.sources["tram"],
                            json.dumps(TRAM), json.dumps(MAP), part, merged],
                           env={**os.environ, "PYTHONHASHSEED": seed}, check=True)
            found.add(merged.read_bytes())
        self.assertEqual(len(found), 1)

    def test_one_failing_operator_keeps_its_last_feed(self):
        first = self.run_builder(TRAM, COAST)
        moved = {**COAST_TRIPS, "3": ("平日", "港", [("1", "08:00:00"), ("2", "08:05:00"), ("3", "08:09:00")])}
        for number, broken in enumerate((None, "text", "station", "few"), 1):
            with self.subTest(broken):
                if broken == "text":
                    self.sources["tram"] = self.base / "broken.zip"
                    self.sources["tram"].write_bytes(b"<html>")
                elif broken == "station":
                    self.serve("tram", TRAM_TRIPS, {**TRAM_STOPS, "4": "五番町"})
                elif broken == "few":
                    self.serve("tram", {"w1": ("平日", "二番町", TRAM_TRIPS["w1"][2][:2])}, TRAM_STOPS)
                else:
                    self.sources["tram"] = None
                    self.serve("coast", moved, COAST_STOPS)
                second = self.run_builder(TRAM, COAST, now=NOW + timedelta(days=number))
                self.assertIn("timetables tram rejected", self.errors)
                self.assertNotEqual(second["version"], first["version"])
                self.assertEqual(second["sources"][0]["fetchedAt"], "2026-12-22T19:00:05Z")
                self.assertEqual(second["sources"][1]["fetchedAt"], f"2026-12-{22 + number}T19:00:05Z")
                rows = self.database(second["version"]).execute(DEPARTURES, ("2026-12-22",)).fetchall()
                self.assertEqual(len(rows), 8)
                self.assertEqual(len(list((self.state / "raw").iterdir())), 2)

    def test_a_feed_whose_licence_is_gone_is_not_taken(self):
        first = self.run_builder(TRAM, COAST)
        self.serve("tram", {**TRAM_TRIPS, "w3": ("平日", "二番町", [("1", "12:00:00"), ("2", "12:03:00")])}, TRAM_STOPS)
        self.unlicensed.add("tram")
        second = self.run_builder(TRAM, COAST, now=NOW + timedelta(days=1))
        self.assertIn("licence not stated", self.errors)
        self.assertEqual(second["version"], first["version"])
        self.assertEqual([source["fetchedAt"] for source in second["sources"]],
                         ["2026-12-22T19:00:05Z", "2026-12-23T19:00:05Z"])

    def test_nothing_is_published_without_every_operator_the_last_file_had(self):
        self.sources["tram"] = None
        with self.assertRaisesRegex(ValueError, "no usable feed for tram"):
            self.run_builder(TRAM, COAST)
        self.assertFalse((self.state / "current.json").exists())
        self.serve("tram", TRAM_TRIPS, TRAM_STOPS)
        first = self.run_builder(TRAM, COAST)
        shutil.rmtree(self.state / "raw")
        self.sources["tram"] = None
        with self.assertRaisesRegex(ValueError, "no usable feed for tram"):
            self.run_builder(TRAM, COAST)
        self.assertEqual(self.manifest(), first)
        self.assertFalse((self.state / "work").exists())

    def test_a_new_operator_that_fails_does_not_hold_the_others_back(self):
        self.run_builder(TRAM)
        self.sources["coast"] = None
        manifest = self.run_builder(TRAM, COAST, now=NOW + timedelta(days=1))
        self.assertEqual([(s["operator"], s["fetchedAt"]) for s in manifest["sources"]],
                         [("市電", "2026-12-23T19:00:05Z")])

    def test_the_merged_file_is_checked_before_it_is_published(self):
        first = self.run_builder(TRAM, COAST)
        merge = convert.merge
        for change in ("DELETE FROM sources WHERE operator='市電'", "DELETE FROM departures WHERE time=28980",
                       "UPDATE days SET service=service+1"):
            def damaged(parts, target):
                merge(parts, target)
                with contextlib.closing(sqlite3.connect(target)) as db, db:
                    db.execute(change)

            with self.subTest(change), mock.patch.object(convert, "merge", damaged):
                with self.assertRaises(ValueError):
                    self.run_builder(TRAM, COAST, now=NOW + timedelta(days=1))
                self.assertEqual(self.manifest(), first)
                self.assertTrue((self.state / f"{first['version']}.sqlite.gz").exists())

    def test_the_previous_version_stays_for_clients_that_just_asked(self):
        versions = []
        for minute in range(3):
            trips = {**COAST_TRIPS, "3": ("平日", "港", [("1", f"08:0{minute}:00"), ("2", "08:05:00")])}
            self.serve("coast", trips, COAST_STOPS)
            versions.append(self.run_builder(TRAM, COAST)["version"])
        self.assertEqual({path.name for path in self.state.glob("*.gz")},
                         {f"{version}.{kind}.gz" for version in versions[1:] for kind in ("sqlite", "reach")})


class DownloadTest(unittest.TestCase):
    def setUp(self):
        holder = tempfile.TemporaryDirectory()
        self.addCleanup(holder.cleanup)
        self.target = Path(holder.name, "feed.zip")
        source = Path(holder.name, "source.zip")
        gtfs(source, TRAM_TRIPS, TRAM_STOPS)
        self.content = content = source.read_bytes()
        self.failures = failures = []
        self.pages = pages = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                if failures:
                    self.send_error(failures.pop())
                    return
                body = pages.pop() if pages else content
                self.send_response(302 if self.path == "/moved" else 200)
                if self.path == "/moved":
                    self.send_header("Location", "http://127.0.0.1/feed")
                self.send_header("Content-Length", str(len(body) + (self.path == "/cut")))
                self.end_headers()
                self.wfile.write(body)

            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *_):
                pass

        server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{server.server_port}"

    def test_download(self):
        build.download(self.url + "/feed", self.target)
        self.assertEqual(self.target.read_bytes(), self.content)

    def test_a_file_behind_a_form_is_asked_for_by_name(self):
        build.download(self.url + "/resource", self.target, {"upload_file": "時刻.csv", "upload_url": ""})
        self.assertEqual(self.target.read_text(), "upload_file=%E6%99%82%E5%88%BB.csv&upload_url=")

    def test_a_licence_must_be_stated_as_it_is_recorded(self):
        page = self.url + "/feed"
        for stated, licence, accepted in [
            ('<a href="https://creativecommons.org/licenses/by/4.0/deed.ja">CC BY</a>', BY, True),
            ('{"url":"https:\\/\\/creativecommons.org\\/licenses\\/by\\/2.1\\/jp\\/"}',
             "https://creativecommons.org/licenses/by/2.1/jp/", True),
            ('<a href="https://creativecommons.org/licenses/by-nc/4.0/">CC BY-NC</a>', BY, False),
            ('<a href="https://gtfs-jp.org/GTFS-RUL(ODPT).pdf">GTFS-RU</a>', BY, False),
            ("<p>表示2.1日本（CC-BY 2.1 JP）のもとで提供</p>", "（CC-BY 2.1 JP）のもとで提供", True),
            ("<p>CC-BY 2.1 JP</p>", "（CC-BY 2.1 JP）のもとで提供", False),
        ]:
            self.pages[:] = [stated.encode()]
            with self.subTest(stated):
                if accepted:
                    build.confirm(page, self.target, licence)
                else:
                    with self.assertRaisesRegex(ValueError, "licence not stated"):
                        build.confirm(page, self.target, licence)

    def test_one_failed_request_is_asked_again(self):
        with mock.patch.object(build, "RETRY_SECONDS", 0):
            self.failures[:] = [503]
            build.download(self.url + "/feed", self.target)
            self.assertEqual(self.target.read_bytes(), self.content)
            self.failures[:] = [503, 503]
            with self.assertRaises(OSError):
                build.download(self.url + "/feed", self.target)

    def test_refuses_long_slow_cut_and_insecure_answers(self):
        with mock.patch.object(build, "DOWNLOAD_LIMIT", 10), self.assertRaisesRegex(ValueError, "download limit"):
            build.download(self.url + "/feed", self.target)
        with mock.patch.object(build, "DOWNLOAD_SECONDS", -1), self.assertRaisesRegex(ValueError, "download limit"):
            build.download(self.url + "/feed", self.target)
        with self.assertRaisesRegex(ValueError, "cut short"):
            build.download(self.url + "/cut", self.target)
        with self.assertRaisesRegex(ValueError, "insecure redirect"):
            build.download(self.url + "/moved", self.target)


SHEETS = {"平日": 6, "土曜": 7, "休日": 8}
BOOK = {**TRAM, "key": "book", "url": "https://example.invalid/book.xls", "from": "2026-12-21", "until": "2027-01-10",
        "files": [{"title": "市電 全駅版", "url": "https://example.invalid/book.xls"}],
        "holidays": [{"from": "2026-12-30", "to": "2027-01-03"}]}
# Three sheets of trains and one of long strings, as Excel 97 stores them.
LEGACY = (
    'c-rlqX>3$g6vxk<tuyU(-%Dvrp?iVpzOYP-ENZkYiK&WF7AsK*XcZ6=6h)#jn2;D_FeZcqKd1@f7ZqHhAB<}PsUaptlcMpHAJ7DiA;5U'
    'gd1sm#I4U*JT;bf#+;`u7zkA=C_kV{u|5xChJdr<s=<SNra7kGRez=&3Kq#fp*!N&^B@gWOL;{=1<$!%BwEVA1By5EY1>ybduQO0X)cZ'
    '8};Ar3zTLb)P-}k`7Ftla!NX-<MMRW{n4IaY+6Smi$&t8!Mc-1a*pq!4afa>*B7gGHe@gGn<Ks_%|y}+{L=59C<A8PL9Yxz!JEp5xOwS'
    'jkO%y-n&2F36>UdvDJHy#^=!O;iTZgO)&RUit7!K$}xWb?@A+D+q7WMw=Izb9${&L-pa;~MRs+I|DJ|IhUP459x;UjSe?B-R+b5cfhQe'
    '6$|7WST~J^xmIGAQl<=Bi6t5*vPt<n`ry-4ax1*!{0w3Y~PsNp1=I^@ew$_#k+tWKM&P4&)DWt`?fp(>aLyJ{I-ASp{@N}ZDSub?1tN('
    'yLqKu_vW#UHTxIGK0OcsGd%QsY-HuWSSUHF5u)3h?26gB%~k{3zW}rSrNyylM}}9IuF{qZtr(~%&b8W96!%)~DvEop4i&|{R;P;MUaLz'
    '*aj(^_qPW-UQBmA$^{OcDwff*o6~#UC7*knXl%-8&aZ#3bmBmF_I#d=HW$9E|T$H6tWpPoKZk5GFS$b3!7iH;HSzMGQ#pTb3>KdbG#+_'
    'eDs?~Q=7Pb0L%A!`^Nm<nDJ1L7=eJ5p6tM8;NYW1CzMXkP*vZ&Q}QWpJ%zLS5)Rb9T5vZ%{<QWkajPRgP#-$_~2<vS^hx_l>PQJ3$eEb'
    '8)|lto>>ld@b>mp>mytBs!N|N1W{)#^Jbi&}jrWl^i|q%3Onos>nbzLT=3)pt@BwfauVqE_EYS=8z~DU1F>-^u@qM_s;?vZ%{<QWkajP'
    'RgP#-$_~2<vS^hx_l>PQJ3$eEb8)|lto>>ld|+dCIEO(@5oDgdPg=r&mwB;`yrRw`SetaJP5=2*MA$kecg)qeblqt_9UO{Qil&AfCM~+'
    'BkbTD+LBE*ZfT|wEmS{EvreOS1=U3m#AW@8Vs0$mL(DU@wchThgUUDYhLm=rZSVbM<$G0oe~LHR_K{_$cNQJ_Hhu_dA!3i-(9a%dHLd2'
    'A16Yp5lS{)-|M-FG^2?qC687csu_yT9HMwws&KcPAfyG<%*)=n<=I3*Tqm3}y&}cvNhDHY_)^K!?NBe})J{pZ0J>kow=b7ZwUXl0H-qU'
    '$M@fke7pOg&qXg}?H1CI{SCrKY2pwT`a9iY(>=7Yk~1=IN8#NPb&S_snKc8xXI*U7logGYbs!Lzp<JbNaNbB2UDLo{dd4233+0cQx&oa'
    'YWNw=Zwb5Y4&zXwbfXr8&dGSqY~p7@klN`G~+r(lm<@pVT;$uKsjBb3!E~vV<A4(sap6J5yOSf8}S7*w-fd3{hc*Xxh1srk$54&EQ?<J'
    'K_s{1@Mk9`E;dZ(b&IHV;`>&FZSPj1It)^>f*nV{s0)es`39ChX1)SjsJg&f6(~X_`fv%@1SyO3ge%?{&$_as`0;q5`a@0|IWq#{OdIS'
    'arq&X(Pz(xcIrEGE|KsQ^-sjVPmKR8R>{z4uZ#~Squz*7A5DpKBgT1lN*-^-IL=9lTq8zqE)yYv@ZvC!i41|rAR?cMut0cmSCA5EMvSz'
    '=e~qo8l-M$2Y!x#R6$meON|?wNh-@NCnaB}{93sk?$Q6iOBFdS_6No$_DwxO@h<qZZF;O581w>RbQ790FL`-L*NFa)csA8g6Ac~2oW}-'
    'wON{FaoqEsMCiI~AenLv~gQOiWRK$H_PlZgs}s32k%6Vn7@8WD9&R0>2T5%o+=7l`RZG%!&m5LHApGEprM)kHKgQ6msFL^LxoLm*}l(Z'
    'WQnK-3b^%EU~8m`TKJCT0o5EF$JGQ6~^}M9gKPULfj;h%wP15Di4MG0`XxjYPCF(IgN}M07CGED+5^bTZK*5G_P>G0`dztweM)F<T&J6'
    'Vb!O9D$faL@yI_1!67{eN4mzB1S|%6Kw*~M#MZO+6BV<_L|Q`hd^`?v4DwAf#@V+AroB!(M3d@iEe@DCSrhz9)ai~Vvvbmf#@Y-5fgm^'
    '(MQBhO!NyxKM{+Wm?sePh**M8xc=MBN{bdPTC`}n-izmSfqW=B%^=@NKtG6%FT&r6=*yyfR}kG(F5Ok|?!*+3^9FJv=rzzypkF8>cMg='
    '*W8RLLIp*G&U1R=?88YU;nB`&~i<xR2-7^5nCoyAeqWcd(c^zhMn44kth4~d`P?#fO7KC{YW-^$oU^asJ24)nPGhkLQkMC$;CWN^TW-}'
    'KPiNpo_#^sG#R>2ng^O)6Q32e5@QP?r5>!$>QCOMb6!ZCQhlkH)<_fgmg>*zQ(PWt*S0G~<yJXbt$_tgub$?pH+WRCM1@Bc5aF<e9'
)


def legacy():
    return zlib.decompress(base64.b85decode(LEGACY))


def at(hours, minutes, seconds=0):
    return (hours * 3600 + minutes * 60 + seconds) / 86400


def trains(hour):
    return [["始発", None, "一番町", "二番町"], ["行先", None, "三ヶ町", "遠い駅"], ["乗り入れ", None, None, 2.0],
            ["一番町(県)", "発", at(hour, 0), None], ["二番町", "着", None, None],
            ["二番町", "発", at(hour, 3, 30), at(23, 58)], ["三ヶ町", "着", at(hour, 7), at(24, 2)],
            [None] * 4, ["始発", None, "一番町", None], ["行先", None, "二番町", None], ["乗り入れ", None, None, None],
            ["一番町(県)", "発", at(0, 5), None], ["二番町", "着", at(0, 9), None]]


def modern(path, sheets):
    main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    shared = sorted({cell for rows in sheets.values() for row in rows for cell in row if isinstance(cell, str)})

    def cell(row, column, value):
        place = f'r="{chr(65 + column)}{row + 1}"'
        if isinstance(value, str):
            return f'<c {place} t="s"><v>{shared.index(value)}</v></c>'
        return f"<c {place}><v>{value!r}</v></c>" if value is not None else f"<c {place}/>"

    with ZipFile(path, "w", ZIP_DEFLATED) as archive:
        archive.writestr("xl/workbook.xml", f'<workbook xmlns="{main}" xmlns:r="{office}"><sheets>' + "".join(
            f'<sheet name="{name}" sheetId="{i}" r:id="r{i}"/>' for i, name in enumerate(sheets, 1)) + "</sheets></workbook>")
        archive.writestr("xl/_rels/workbook.xml.rels", "<Relationships>" + "".join(
            f'<Relationship Id="r{i}" Target="worksheets/{i}.xml"/>' for i in range(1, len(sheets) + 1)) + "</Relationships>")
        archive.writestr("xl/sharedStrings.xml", f'<sst xmlns="{main}">' + "".join(
            f"<si><r><t>{text[:1]}</t></r><r><t>{text[1:]}</t></r><rPh><t>読み</t></rPh></si>" for text in shared) + "</sst>")
        for i, rows in enumerate(sheets.values(), 1):
            archive.writestr(f"xl/worksheets/{i}.xml", f'<worksheet xmlns="{main}"><sheetData>' + "".join(
                f"<row>{''.join(cell(r, c, value) for c, value in enumerate(row))}</row>"
                for r, row in enumerate(rows)) + "</sheetData></worksheet>")


class WorkbookTest(Fixture):
    def book(self, sheets=None):
        path = self.base / "book"
        modern(path, sheets or {f"({day}\u3000三ヶ町方面)": trains(hour) for day, hour in SHEETS.items()})
        return path

    def test_both_formats_read_alike(self):
        old = self.base / "old"
        old.write_bytes(legacy())
        read = workbook.read(old.read_bytes())
        extra = read.pop("x")
        self.assertEqual({key: [row for row in rows if any(row)] for key, rows in read.items()},
                         {key: [row + [None] * (4 - len(row)) for row in rows if any(row)]
                          for key, rows in workbook.read(self.book().read_bytes()).items()})
        self.assertEqual([row[0] for row in extra], ["長い文字列" * 40 + str(i) for i in range(60)])
        self.assertEqual([extra[0][1:], extra[1][1]], [[12.0, -3.25, 0.01], 2147483648.0])

    def test_anything_else_is_refused(self):
        path = self.base / "page"
        for content, reason in [(b"<html>", "not a workbook"), (legacy()[:4096], "")]:
            path.write_bytes(content)
            with self.assertRaisesRegex(Exception, reason):
                workbook.read(path.read_bytes())

    def test_a_column_becomes_a_train(self):
        runs = [run for run in columns.runs(workbook.read(self.book().read_bytes())) if run.service == "平日"]
        self.assertEqual([(run.head, [(call.station, columns.clock(call.arrive), columns.clock(call.depart)) for call in run.calls])
                          for run in runs], [
            ("三ヶ町", [("一番町", "06:00:00", "06:00:00"), ("二番町", "06:03:30", "06:03:30"), ("三ケ町", "06:07:00", "06:07:00")]),
            ("遠い駅", [("二番町", "23:58:00", "23:58:00"), ("三ケ町", "24:02:00", "24:02:00")]),
            ("二番町", [("一番町", "24:05:00", "24:05:00"), ("二番町", "24:09:00", "24:09:00")])])
        self.assertEqual(len({run.id for run in runs}), 3)

    def test_a_changed_layout_is_refused(self):
        good = trains(6)
        for change, reason in [
            (lambda rows: rows[0].__setitem__(2, "二番町"), "train"), (lambda rows: rows[1].__setitem__(2, None), "train"),
            (lambda rows: rows[2].__setitem__(3, None), "train"), (lambda rows: rows[2].__setitem__(0, "備考"), "sheet heads"),
            (lambda rows: rows[5].__setitem__(2, "運休"), "time at"), (lambda rows: rows[5].__setitem__(2, at(5, 0)), "time goes back"),
        ]:
            rows = [list(row) for row in good]
            change(rows)
            with self.subTest(reason), self.assertRaisesRegex(ValueError, reason):
                list(columns.runs({"(平日\u3000三ヶ町方面)": rows}))
        with self.assertRaisesRegex(ValueError, "sheet"):
            list(columns.runs({"運賃表": good}))

    def test_lists_are_published_like_a_feed(self):
        files = [{"title": day, "url": f"https://example.invalid/{name}.csv", "service": service}
                 for name, day, service in [("w", "平日ダイヤ", "平日"), ("h", "休日ダイヤ", "土休")]]
        config = {**BOOK, "url": files[0]["url"], "files": files, "stations": {"中央": "b"}}
        for name, hour in [("w", 6), ("h", 9)]:
            path = self.sources[f"{name}.csv"] = self.base / f"{name}.csv"
            path.write_bytes("\r\n".join(["始発駅 ,,一番町,中央", "行先駅 ,,三ヶ町,三ヶ町", f"一番町 ,,{hour}:00,",
                                          f"中央 ,,{hour}:03,23:59", f"三ヶ町 ,,{hour}:07,0:03", ""]).encode("cp932"))
        manifest = self.run_builder(config)
        self.assertEqual(manifest["sources"][0]["files"], [{key: file[key] for key in ("title", "url")} for file in files])
        db = self.database(manifest["version"])
        for day, hour in {"2026-12-24": 6, "2026-12-26": 9, "2026-12-30": 9, "2027-01-04": 6}.items():
            rows = [(row[0], row[2], row[4]) for row in db.execute(DEPARTURES, (day,))]
            self.assertEqual(rows, [("a", hour * 3600, "b"), ("b", hour * 3600 + 180, "c"), ("b", 86340, "c")], day)
        for text, reason in [("始発駅,一番町\n行先駅,三ヶ町\n一番町,6:00\n三ヶ町,6:0", "cell"),
                             ("始発駅,一番町\n行先駅,二番町\n一番町,6:00\n三ヶ町,6:07", "train"),
                             ("始発駅,一番町\n行先駅,三ヶ町\n一番町,6:00\n三ヶ町", "columns")]:
            path.write_bytes(text.encode("cp932"))
            with self.subTest(text), self.assertRaisesRegex(ValueError, reason):
                list(columns.listed(path, 1, "平日"))

    def test_rows_are_published_like_a_feed(self):
        files = [{"title": day, "url": f"https://example.invalid/resource/?id={day}", "service": service,
                  "post": {"upload_file": day}} for day, service in [("平日", "平日"), ("土休", "土休")]]
        config = {**BOOK, "url": files[0]["url"], "files": files, "form": "rows", "beyond": ["隣の駅"], "stations": {"中央": "b"}}
        for day, hour in [("平日", 6), ("土休", 9)]:
            path = self.sources[day] = self.base / day
            path.write_text(f"\ufeff{day} 列車時刻表,,,,,\n行先（終着）,始発,一番町,中央,三ヶ町,隣の駅\n"
                            f"三ヶ町,隣の駅,{hour}:00,{hour}:03,{hour}:07,{hour - 1}:50\n隣の駅,中央,,23:59,0:03,0:12\n,,,,,\n", encoding="utf-8")
        manifest = self.run_builder(config)
        self.assertEqual(manifest["sources"][0]["files"], [{key: file[key] for key in ("title", "url")} for file in files])
        db = self.database(manifest["version"])
        for day, hour in {"2026-12-24": 6, "2026-12-26": 9}.items():
            rows = [(row[0], row[2], row[3], row[4]) for row in db.execute(DEPARTURES, (day,))]
            self.assertEqual(rows, [("a", hour * 3600, "三ヶ町", "b"), ("b", hour * 3600 + 180, "三ヶ町", "c"),
                                    ("b", 86340, "隣の駅", "c")], day)
        head = "行先,始発,一番町,中央,三ヶ町\n"
        for text, reason in [("三ヶ町,一番町,6:00,,6:07", "heads"), (head + "三ヶ町,一番町,6:00,6:7,6:09", "cell"),
                             (head + "三ヶ町,一番町,6:00,5:03,6:07", "goes back"), (head + "中央,一番町,6:00,6:03,6:07", "train"),
                             (head + "三ヶ町,一番町,,,6:07", "train"), (head + "三ヶ町,一番町,6:00,6:03", "columns")]:
            path.write_text(text, encoding="utf-8")
            with self.subTest(text), self.assertRaisesRegex(ValueError, reason):
                list(columns.rowed(path, 1, "平日", ()))

    def test_marked_rows_are_published_like_a_feed(self):
        files = [{"title": day, "url": f"https://example.invalid/{day}.csv", "service": day} for day in ("平日", "土休")]
        config = {**BOOK, "url": files[0]["url"], "files": files, "form": "marks", "stations": {"中央": "b"}}
        for day, hour in [("平日", 6), ("土休", 9)]:
            path = self.sources[f"{day}.csv"] = self.base / f"{day}.csv"
            path.write_bytes(f",一番町,中央(広場前),三ヶ町\r\n２\u3000三ヶ,{hour}:00,{hour}:03,{hour}:07\r\n中\u3000三ヶ町,,23:59,0:03\r\n"
                             f"中央,{hour}:10,{hour}:13,\r\n,,,\r\n".encode("cp932"))
        db = self.database(self.run_builder(config)["version"])
        for day, hour in {"2026-12-24": 6, "2026-12-26": 9}.items():
            rows = [(row[0], row[2], row[3], row[4]) for row in db.execute(DEPARTURES, (day,))]
            self.assertEqual(rows, [("a", hour * 3600, "三ヶ町", "b"), ("b", hour * 3600 + 180, "三ヶ町", "c"),
                                    ("a", hour * 3600 + 600, "中央", "b"), ("b", 86340, "三ヶ町", "c")], day)
        head = ",一番町,中央,三ヶ町\n"
        for text, reason in [("行先,一番町\n", "heads"), (head + "三ヶ町,6:00,6:7,6:09", "cell"), (head + "三ヶ町,6:00,5:03,6:07", "goes back"),
                             (head + "中央,6:00,6:03,6:07", "tram"), (head + "中\u3000三ヶ町,6:00,6:03,6:07", "tram"),
                             (head + "三ヶ町,,,6:07", "tram"), (head + "三ヶ町,6:00,6:03", "columns")]:
            path.write_bytes(text.encode("cp932"))
            with self.subTest(text), self.assertRaisesRegex(ValueError, reason):
                list(columns.marked(path, 1, "平日"))

    def linked(self, *rows, heads=()):
        path = self.base / "linked.xlsx"
        heads = heads or ("行き先", "種別", "一番町_発", "中央_着", "四番町_着", "四番町_発", "中央_発", "三ヶ町_着", "隣の駅_着", "備考")
        modern(path, {"LinkTable": [["#LINK"], ["#property", "列車番号", *heads], ["#object_type_xsd", "string"],
                                    *([float(i), *row] for i, row in enumerate(rows, 1)), [None]]})
        return path

    def test_named_columns_are_published_like_a_feed(self):
        holiday = "土休日及び12/29～1/3"
        self.sources["linked.xlsx"] = self.linked(
            [600.0, "駅経由三ヶ町", "普通", at(6, 0), at(6, 3), at(6, 8), at(6, 12), at(6, 15), at(6, 20), None, "福井駅経由"],
            ["700Ｋ", "隣の駅（平日）", "急行", " 7:00", "→", None, None, "7:03", at(7, 7), at(7, 9), "平日は「隣の駅行き」"],
            ["700Ｋ", "四番町（土休日等）", "急行", at(7, 0), at(7, 3), at(7, 8), None, None, None, None, holiday + "は「四番町駅行き」"],
            [800.0, "三ヶ町", "普通", at(8, 0), at(8, 3), at(8, 8), at(8, 12), at(8, 15), at(38, 20), None,
             holiday + "運休(一番町－四番町間)"],
            [900.0, "三ヶ町", "普通", at(9, 0), None, None, None, at(8, 3), at(9, 7), None, holiday + "運休"],
            [1000.0, "三ヶ町", "急行", at(10, 0), None, None, None, at(10, 3), at(10, 7), None, "運転日注意"],
            [2359.0, "三ヶ町", "普通", at(23, 59), None, None, None, 0.0, at(0, 4), None, holiday + "運休"])
        file = {"title": "市電", "url": "https://example.invalid/linked.xlsx", "running": {"900": None, "2359": "毎日"},
                "fixes": [["800", "三ヶ町_着", "38:20", "8:20"], ["600", "一番町_発", "5:59", "6:01"]]}
        config = {**BOOK, "url": file["url"], "files": [file], "form": "linkdata", "beyond": ["隣の駅"], "stations": {"中央": "b"}}
        manifest = self.run_builder(config)
        self.assertEqual(manifest["sources"][0]["files"], [{"title": "市電", "url": file["url"]}])
        db = self.database(manifest["version"])
        read = lambda day: [(row[0], columns.clock(row[2])[:5], row[3], row[4]) for row in db.execute(DEPARTURES, (day,))]
        daily = [("a", "06:00", "三ヶ町", "b"), ("d", "06:12", "三ヶ町", "b"), ("b", "06:15", "三ヶ町", "c")]
        last = [("a", "23:59", "三ヶ町", "b"), ("b", "24:00", "三ヶ町", "c")]
        late = [("d", "08:12", "三ヶ町", "b"), ("b", "08:15", "三ヶ町", "c")]
        self.assertEqual(read("2026-12-24"), daily + [("a", "07:00", "隣の駅", "b"), ("b", "07:03", "隣の駅", "c"),
                                                      ("a", "08:00", "三ヶ町", "b")] + late + last)
        self.assertEqual(read("2026-12-30"), daily + [("a", "07:00", "四番町", "b")] + late + last)
        grades = db.execute("""SELECT DISTINCT head.text, kind.text FROM departures JOIN labels head ON head.id=label
                               JOIN labels kind ON kind.id=kind ORDER BY 1""").fetchall()
        self.assertEqual(sorted(grades), [("三ヶ町", "普通"), ("四番町", "急行"), ("隣の駅", "急行")])

    def test_each_railway_keeps_its_own_part_of_a_through_train(self):
        rows = [["7Ｒ", "四番町", "普通", at(7, 0), None, None, None, at(7, 3), None, None, None],
                ["8", "三ヶ町", "普通", at(8, 0), None, None, None, at(8, 3), at(8, 7), at(8, 9), None]]
        path = self.linked(*rows, ["9", "役場", "普通", None, None, None, None, None, None, at(9, 0), None])
        part, = columns.linked(path, 1, {}, ("一番町", "四番町", "隣の駅"))
        self.assertEqual((part.head, [call.station for call in part.calls]), ("三ヶ町", ["中央", "三ケ町"]))
        heads = ("列車種別", "始発～行先", "一番町", "中央", "三ヶ町公園前")
        path = self.linked(["1", "電", "一番町～三ヶ町", at(6, 0), at(6, 3), at(6, 7)],
                           ["2", "快速電（日・祝・振休・年末年始　運休）", "一番町～中央", at(7, 0), at(7, 3), "←止"],
                           ["3", "相直電", "一番町～中央", at(8, 0), at(8, 3), None], heads=heads)
        self.assertEqual([(run.service, run.head, len(run.calls), run.kind) for run in columns.linked(path, 1, {}, ())],
                         [("毎日", "三ヶ町公園前", 3, "普通"), ("平土", "中央", 2, "快速")])

    def test_named_columns_that_changed_are_refused(self):
        good = ["1", "三ヶ町", "普通", at(6, 0), None, None, None, at(6, 3), at(6, 7), None, None]
        for place, value, file, reason in [
            (1, "四番町", {}, "train"), (10, "木曜運休", {}, "note"), (7, "未定", {}, "cell"), (7, at(5, 0), {}, "goes back"),
            (2, "特別", {}, "train type"),
            (0, "1", {"running": {"2": None}}, "without"), (3, None, {"fixes": [["1", "三ヶ町_着", "6:07", ""]]}, "train"),
        ]:
            row = list(good)
            row[place] = value
            with self.subTest(reason), self.assertRaisesRegex(ValueError, reason):
                list(columns.linked(self.linked(row), 1, file, ()))
        with self.assertRaisesRegex(ValueError, "heads"):
            modern(self.base / "linked.xlsx", {"LinkTable": [["列車番号", "行き先"], ["1", "三ヶ町"]]})
            list(columns.linked(self.base / "linked.xlsx", 1, {}, ()))

    def test_a_workbook_is_published_like_a_feed(self):
        self.sources["book.xls"] = self.book()
        manifest = self.run_builder(BOOK)
        source, = manifest["sources"]
        self.assertEqual((source["files"], source["start"], source["end"]), (BOOK["files"], "20261221", "20270110"))
        db = self.database(manifest["version"])
        read = lambda day: [(row[0], row[2], row[3], row[4]) for row in db.execute(DEPARTURES, (day,))]
        self.assertEqual(read("2026-12-24"), [("a", 21600, "三ヶ町", "b"), ("b", 21810, "三ヶ町", "c"),
                                              ("b", 86280, "遠い駅", "c"), ("a", 86700, "二番町", "b")])
        for day, hour in {"2026-12-26": 7, "2026-12-27": 8, "2026-12-30": 8, "2027-01-02": 8, "2027-01-04": 6}.items():
            self.assertEqual(read(day)[0][1], hour * 3600, day)
        self.sources["book.xls"] = None
        self.assertEqual(self.run_builder(BOOK), manifest)
        self.assertIn("rejected", self.errors)


def board(name, heads, *departures):
    return boards.Board("", name, heads, {"平日": sorted(departures)})


class BoardsTest(unittest.TestCase):
    def test_a_board_is_read_by_its_marks(self):
        rows = [["一番町駅（三ヶ町方面）", None, None, None, None, None], ["平日", None, None, "土曜・日曜・休日", None, None],
                [5.0, "30", None, 6.0, "05", None], [0.0, "★", "07", 0.0, None, "09"], ["備考", None, None, None, None, None],
                ["無印…三ヶ町行", "★…二番町行", None, None, None, None]]
        (sheet, read), = boards.read({"上り": rows}, "H01")
        self.assertEqual((sheet, read.name, read.heads), ("上り", "一番町", {"無印": "三ヶ町", "★": "二番町"}))
        self.assertEqual(read.departures, {"平日": [(330, "無印"), (1447, "★")], "土休": [(365, "無印"), (1449, "無印")]})
        rows[2][1], rows[2][2] = "30", "10"
        with self.assertRaisesRegex(ValueError, "order"):
            list(boards.read({"上り": rows}, "H01"))

    def test_departures_become_the_trains_that_make_them(self):
        ring, harbour = {"無印": "金山", "回": "左回り", "港": "名古屋港"}, {"無印": "名古屋港"}
        starts = range(360, 420, 5)
        line = {
            ("M", "下り"): {1: board("金山", ring, (390, "港")),
                          2: board("東別院", ring, *((time + 2, "無印") for time in starts), (388, "港")),
                          3: board("上前津", ring, *((time, "無印") for time in starts), (386, "回"))},
            ("E", "下り"): {2: board("日比野", harbour, (392, "無印")), 3: board("六番町", harbour)},
            ("E", "上り"): {1: board("金山", {})}, ("M", "上り"): {},
        }
        way = boards.Way(line, "下り")
        trains, lost = boards.link(way, "平日", lambda here, there: 2)
        self.assertEqual(lost, [])
        branch, = [train for train in trains if train[-1][0][0] == "E"]
        self.assertEqual([(way.names[stop], time, head) for stop, time, head, _, _ in branch],
                         [("上前津", 386, "左回り"), ("東別院", 388, "名古屋港"), ("金山", 390, "名古屋港"), ("日比野", 392, "名古屋港")])
        line["E", "下り"][2] = board("日比野", harbour)
        self.assertEqual(len(boards.link(boards.Way(line, "下り"), "平日", lambda here, there: 2)[1]), 1)

    def test_one_line_can_stay_away_on_days_the_others_run(self):
        call = [columns.Call("一番町", 36000, 36000, "三ヶ町"), columns.Call("三ヶ町", 36120, 36120)]
        config = {"form": "boards", "from": "2026-12-28", "until": "2027-01-05", "files": [
            {"withdrawn": [{"from": "2026-12-31", "to": "2027-01-03"}]}, {}]}
        trains = [columns.Run(f"{key}-1", key, "三ヶ町", call) for key in ("平日", "土休", "平日H", "土休H")]
        with mock.patch.object(boards, "letters", lambda path: {path}), \
                mock.patch.object(boards, "runs", lambda paths, apart: trains):
            columns.pack(["H", "S"], config, target := io.BytesIO())
        with ZipFile(target) as archive:
            days = archive.read("calendar_dates.txt").decode().split()[1:]
        self.assertEqual(days, [f"{key},{day},2" for key in ("土休H", "平日H")
                                for day in ("20261231", "20270101", "20270102", "20270103")])
        with mock.patch.object(boards, "collect", lambda paths: {}), self.assertRaisesRegex(ValueError, "sharing"):
            next(boards.runs([], {"E": []}))

    def test_the_shortest_shift_that_fits_is_the_way(self):
        times = {"a": {0, 5, 10, 15}, "b": {2, 7, 12, 17}, "c": {100}}
        long = boards.minutes(times, None)
        self.assertEqual([long("a", "b"), long("a", "c")], [2, 2])


def page(title, *ways):
    def rows(times):
        return "".join(f"<tr class=listRow1><th scope=row>{hour}時</th><td><p>{minutes}</p></td></tr>" for hour, minutes in times)
    return ("<html><body><h1>" + title + "</h1><p>三ヶ町方面</p>" + "".join(
        f"<h2>{towards}方面</h2>" + "".join(f"<h3>&nbsp;{day}</h3><table><tbody>{rows(times)}</tbody></table>{note}"
                                             for day, times, note in days)
        for towards, days in ways) + "<h2>このページについてのお問い合わせ</h2><p>交通局</p></body></html>").encode("utf-8")


WEEKDAY, WEEKEND = "平日", "土曜日・日曜日・祝日"
FIRST_STOP = page("本線一番町駅時刻表（A01）", ("三ヶ町", [
    (WEEKDAY, [(6, "00 10※1&nbsp;20"), (7, ""), (0, "05")], "<p>※1 二番町行き</p>"), (WEEKEND, [(9, "00")], "")]))
MIDDLE_STOP = page("本線二番町駅時刻表（A02）",
                   ("三ヶ町", [(WEEKDAY, [(6, "03 23 30"), (0, "08")], ""), (WEEKEND, [(9, "03")], "")]),
                   ("一番町", [(WEEKDAY, [(7, "04")], ""), (WEEKEND, [(9, "34")], "")]))
LAST_STOP = page("本線三ヶ町駅時刻表（A03）", ("一番町", [(WEEKDAY, [(7, "00")], ""), (WEEKEND, [(9, "30")], "")]))


class PagesTest(Fixture):
    def serve_pages(self, *contents):
        files = []
        for number, content in enumerate(contents, 1):
            path = self.sources[f"{number}.html"] = self.base / f"{number}.html"
            path.write_bytes(content)
            files.append({"title": f"{number}", "url": f"https://example.invalid/{number}.html"})
        return files

    def test_a_page_is_read_by_its_headings(self):
        letter, number, found = pages.read(FIRST_STOP)
        self.assertEqual((letter, number, list(found)), ("A", 1, ["三ヶ町"]))
        board = found["三ヶ町"]
        self.assertEqual((board.name, board.heads), ("一番町", {"※1": "二番町"}))
        self.assertEqual(board.departures, {"平日": [(360, "無印"), (370, "※1"), (380, "無印"), (1445, "無印")], "土休": [(540, "無印")]})
        self.assertEqual(list(pages.read(MIDDLE_STOP)[2]), ["三ヶ町", "一番町"])
        for change, reason in [(("本線一番町駅時刻表", "一番町駅"), "title"), ((WEEKEND, "土曜日"), "A01 days 土曜日"),
                               (("00 10※1", "00 1０分"), "row"), (("<p>※1 二番町行き</p>", ""), "marks"),
                               (("00 10※1&nbsp;20", "10※1 00 20"), "order"), (("<h3>&nbsp;" + WEEKEND, "<h4>"), "days"),
                               (("<h2>三ヶ町方面</h2>", ""), "without a table")]:
            with self.subTest(change), self.assertRaisesRegex(ValueError, reason):
                pages.read(FIRST_STOP.decode("utf-8").replace(*change).encode("utf-8"))

    def test_pages_are_published_like_a_feed(self):
        files = self.serve_pages(FIRST_STOP, MIDDLE_STOP, LAST_STOP)
        config = {**BOOK, "url": files[0]["url"], "files": files, "form": "pages", "license": BOOK["terms"],
                  "permitted": {"by": "市交通局", "on": "2026-12-20", "terms": "自由に利用できる。"}}
        manifest = self.run_builder(config)
        self.assertEqual(manifest["sources"][0]["license"], BOOK["terms"])
        db = self.database(manifest["version"])
        rows = [(row[0], row[2], row[3], row[4]) for row in db.execute(DEPARTURES, ("2026-12-24",))]
        self.assertEqual(rows, [("a", 21600, "三ヶ町", "b"), ("b", 21780, "三ヶ町", "c"), ("a", 22200, "二番町", "b"),
                                ("a", 22800, "三ヶ町", "b"), ("b", 22980, "三ヶ町", "c"), ("b", 23400, "三ヶ町", "c"),
                                ("c", 25200, "一番町", "b"), ("b", 25440, "一番町", "a"),
                                ("a", 86700, "三ヶ町", "b"), ("b", 86880, "三ヶ町", "c")])
        rows = [(row[0], row[2], row[3], row[4]) for row in db.execute(DEPARTURES, ("2026-12-26",))]
        self.assertEqual(rows, [("a", 32400, "三ヶ町", "b"), ("b", 32580, "三ヶ町", "c"),
                                ("c", 34200, "一番町", "b"), ("b", 34440, "一番町", "a")])
        trains = {run.id: [(call.station, call.depart) for call in run.calls]
                  for run in pages.runs([self.sources[f"{number}.html"] for number in (3, 1, 2)])}
        self.assertEqual(trains["A-三ヶ町-平日-1"], [("一番町", 21600), ("二番町", 21780), ("三ヶ町", 22020)])
        self.assertEqual(trains["A-三ヶ町-平日-2"], [("一番町", 22200), ("二番町", 22380)])
        self.assertEqual(trains["A-三ヶ町-平日-4"], [("二番町", 23400), ("三ヶ町", 23640)])
        self.assertEqual(trains["A-一番町-平日-1"], [("三ヶ町", 25200), ("二番町", 25440), ("一番町", 25620)])

    def test_pages_that_do_not_make_whole_trains_are_refused(self):
        def runs(*contents):
            self.serve_pages(*contents)
            return list(pages.runs([self.sources[f"{number}.html"] for number in range(1, len(contents) + 1)]))
        middle = MIDDLE_STOP.decode("utf-8")
        for contents, reason in [
                ((FIRST_STOP, middle.replace("03 23 30", "03 30").encode("utf-8"), LAST_STOP), "1 trains lost A 三ヶ町 平日"),
                ((FIRST_STOP, MIDDLE_STOP), "line A towards"), ((FIRST_STOP, LAST_STOP), "line A pages"),
                ((FIRST_STOP, MIDDLE_STOP, LAST_STOP, MIDDLE_STOP), "A02 twice"),
                ((FIRST_STOP.replace("二番町行き".encode("utf-8"), "四番町行き".encode("utf-8")), MIDDLE_STOP, LAST_STOP),
                 "line A towards 四番町"),
                ((FIRST_STOP, middle.replace("一番町方面", "四番町方面").encode("utf-8"), LAST_STOP), "line A")]:
            with self.subTest(reason), self.assertRaisesRegex(ValueError, reason):
                runs(*contents)


class ConfigurationTest(unittest.TestCase):
    railmap = json.loads((ROOT / "timetables/map.json").read_text(encoding="utf-8"))

    def test_shipped_feeds(self):
        feeds = {feed["operator"]: feed for feed in build.load_feeds(ROOT / "timetables/feeds.json", self.railmap)}
        self.assertEqual(set(feeds), {"都営", "とさでん交通", "弘南鉄道", "山形鉄道", "明知鉄道", "伊勢鉄道", "熊本市", "熊本電気鉄道",
                                      "豊橋鉄道", "岡山電気軌道", "福岡市地下鉄", "万葉線", "神戸市営", "名古屋市営",
                                      "高松琴平電気鉄道", "沖縄都市モノレール", "京都市営", "仙台市地下鉄", "福井鉄道", "えちぜん鉄道",
                                      "富山地方鉄道", "函館市", "札幌市営"})
        # The first two ask for a link to the operator's own site.
        self.assertEqual({name for name, feed in feeds.items() if "homepage" in feed}, {"豊橋鉄道", "岡山電気軌道", "福岡市地下鉄", "神戸市営"})
        self.assertEqual([file["title"] for file in feeds["福岡市地下鉄"]["files"]], ["空港線・箱崎線時刻表全駅版", "七隈線時刻表全駅版"])
        # The weekend list of the coast line holds trains its public timetable does not.
        self.assertEqual([file["service"] for file in feeds["神戸市営"]["files"] if file["title"].startswith("海岸線")], ["平日", "平日"])
        self.assertEqual(feeds["熊本市"]["withdrawn"], [{"from": "2026-12-29", "to": "2027-01-03"}])
        self.assertEqual([name for name, feed in feeds.items() if feed["license"] not in build.OPEN_LICENSES], ["札幌市営"])
        self.assertEqual((feeds["札幌市営"]["permitted"]["on"], len(feeds["札幌市営"]["files"])), ("2026-12-28", 49))
        for operator in feeds:
            network = convert.Network(self.railmap, operator)
            for station, name in self.railmap["stations"]:
                if station in network.near:
                    self.assertEqual(network.station(name), station)

    def test_only_open_sources_are_accepted(self):
        with tempfile.TemporaryDirectory() as base:
            path = Path(base, "feeds.json")
            good = {**TRAM, "operator": "熊本市"}
            for change, reason in [
                ({"license": "https://gtfs-jp.org/GTFS-RUL(ODPT).pdf"}, "license"),
                ({"url": "https://api.odpt.org/api/v4/files/x.zip"}, "source"),
                ({"url": "https://api-challenge.odpt.org/api/v4/files/x.zip"}, "source"),
                ({"url": "http://example.invalid/x.zip"}, "source"),
                ({"page": ""}, "page"), ({"homepage": "example.invalid"}, "homepage"), ({"terms": "file:///x"}, "terms"),
                ({"credit": " "}, "credit"), ({"title": ""}, "credit"),
                ({"operator": "ことでん"}, "operator"), ({"key": "../x"}, "invalid feed"),
                ({"extra": 1}, "invalid feed"), ({"until": "20270101"}, "date|Invalid"),
                ({"withdrawn": [{"from": "2027-01-01", "to": "2027-02-30"}]}, "date|day"),
                ({"files": BOOK["files"]}, "files"), ({"form": "boards"}, "form"), ({"beyond": ["中央"]}, "form"),
                ({**BOOK, "operator": "熊本市", "form": "rows"}, "form"), ({"stations": {"中央": "zzz"}}, "stations"),
                ({**BOOK, "operator": "熊本市", "files": [{**BOOK["files"][0], "service": "日曜"}]}, "files"),
                ({**BOOK, "operator": "熊本市", "files": [{**BOOK["files"][0], "running": {"1": None}}]}, "form"),
                ({**BOOK, "operator": "熊本市", "form": "linkdata", "files": [{**BOOK["files"][0], "running": {"1": "日曜"}}]}, "files"),
                ({**BOOK, "operator": "熊本市", "files": [{**BOOK["files"][0], "withdrawn": []}]}, "form"),
                ({**BOOK, "operator": "熊本市", "files": [{"title": "x", "url": "https://other.invalid/book.xls"}]}, "files"),
                ({**BOOK, "operator": "熊本市", "files": [{"title": "", "url": BOOK["url"]}]}, "files"),
                ({"permitted": {"by": "市交通局", "on": "2026-12-20", "terms": "自由に利用できる。"}}, "permitted"),
                ({"license": TRAM["terms"], "permitted": {"by": "市交通局", "on": "2026-12-20"}}, "permitted"),
                ({"license": TRAM["terms"], "permitted": {"by": " ", "on": "2026-12-20", "terms": "自由"}}, "permitted"),
                ({"license": TRAM["terms"], "permitted": {"by": "市交通局", "on": "12-20", "terms": "自由"}}, "permitted|Invalid"),
                ({"license": TRAM["terms"], "stated": "自由", "permitted": {"by": "市交通局", "on": "2026-12-20", "terms": "自由"}},
                 "permitted"),
                ({"license": TRAM["terms"]}, "license"),
            ]:
                path.write_text(json.dumps([{**good, **change}]), encoding="utf-8")
                with self.subTest(change), self.assertRaisesRegex(ValueError, reason):
                    build.load_feeds(path, self.railmap)
            path.write_text(json.dumps([good, {**good, "key": "other"}]), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "duplicate operator"):
                build.load_feeds(path, self.railmap)

    def test_the_image_carries_the_builder_and_the_app_only_reads(self):
        self.assertIn("COPY deploy/timetables/ /bundle/timetables/", (ROOT.parent / "Dockerfile").read_text())
        self.assertIn("!deploy/timetables/*.py", (ROOT.parent / ".dockerignore").read_text())
        compose = (ROOT / "compose.yaml").read_text()
        self.assertIn("ROAD_TIMETABLE_DIRECTORY: /var/lib/road-timetables\n", compose)
        self.assertIn("- ${STATE}/timetables:/var/lib/road-timetables:ro\n", compose)


if __name__ == "__main__":
    unittest.main()
