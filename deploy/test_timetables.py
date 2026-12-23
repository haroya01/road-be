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
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT / "timetables"))

import build
import convert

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

    def fetch(self, url, target):
        path = self.sources[url.rsplit("/", 1)[1]]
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

    def test_a_licence_must_be_stated_as_it_is_recorded(self):
        page = self.url + "/feed"
        for stated, licence, accepted in [
            ('<a href="https://creativecommons.org/licenses/by/4.0/deed.ja">CC BY</a>', BY, True),
            ('{"url":"https:\\/\\/creativecommons.org\\/licenses\\/by\\/2.1\\/jp\\/"}',
             "https://creativecommons.org/licenses/by/2.1/jp/", True),
            ('<a href="https://creativecommons.org/licenses/by-nc/4.0/">CC BY-NC</a>', BY, False),
            ('<a href="https://gtfs-jp.org/GTFS-RUL(ODPT).pdf">GTFS-RU</a>', BY, False),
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


class ConfigurationTest(unittest.TestCase):
    railmap = json.loads((ROOT / "timetables/map.json").read_text(encoding="utf-8"))

    def test_shipped_feeds(self):
        feeds = {feed["operator"]: feed for feed in build.load_feeds(ROOT / "timetables/feeds.json", self.railmap)}
        self.assertEqual(set(feeds), {"都営", "とさでん交通", "弘南鉄道", "山形鉄道", "明知鉄道", "伊勢鉄道", "熊本市", "熊本電気鉄道",
                                      "豊橋鉄道", "岡山電気軌道"})
        # Both ask for a link to the operator's own site.
        self.assertEqual({name for name, feed in feeds.items() if "homepage" in feed}, {"豊橋鉄道", "岡山電気軌道"})
        self.assertEqual(feeds["熊本市"]["withdrawn"], [{"from": "2026-12-29", "to": "2027-01-03"}])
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
