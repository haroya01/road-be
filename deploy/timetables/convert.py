import csv
import io
import re
import sqlite3
import unicodedata
from collections import Counter, defaultdict, namedtuple
from contextlib import closing
from datetime import date, timedelta
from statistics import median
from zipfile import ZipFile

UNPACKED_LIMIT = 32 * 1024 * 1024
DAYS_LIMIT = 1100
TABLES = ("feed_info", "calendar", "calendar_dates", "stops", "routes", "trips", "stop_times")
WEEK = "monday tuesday wednesday thursday friday saturday sunday".split()

SCHEMA = """
CREATE TABLE sources(operator TEXT PRIMARY KEY, credit TEXT, license TEXT, start TEXT, end TEXT,
                     title TEXT, page TEXT, homepage TEXT);
CREATE TABLE days(day TEXT, service INTEGER, PRIMARY KEY(day,service)) WITHOUT ROWID;
CREATE TABLE labels(id INTEGER PRIMARY KEY, text TEXT);
CREATE TABLE codes(id INTEGER PRIMARY KEY, code TEXT UNIQUE);
CREATE TABLE departures(station INTEGER, line INTEGER, service INTEGER, time INTEGER, label INTEGER, next INTEGER,
                        kind INTEGER, train INTEGER, PRIMARY KEY(station,line,service,time,label,next,train)) WITHOUT ROWID;
CREATE TABLE trains(id INTEGER PRIMARY KEY, number TEXT, owner TEXT, last INTEGER, arrive INTEGER);
CREATE TABLE reach_nodes(id INTEGER PRIMARY KEY, station TEXT, line TEXT, stop TEXT);
CREATE TABLE reach_paths(id INTEGER PRIMARY KEY, a INTEGER, b INTEGER, hops TEXT);
CREATE TABLE reach_legs(depart INTEGER, train INTEGER, seq INTEGER, service INTEGER, arrive INTEGER,
                        path INTEGER, board INTEGER, exit INTEGER, PRIMARY KEY(depart,train,seq)) WITHOUT ROWID;
CREATE TABLE runs(line TEXT, a TEXT, b TEXT, seconds INTEGER, PRIMARY KEY(line,a,b)) WITHOUT ROWID;
"""

TOEI = "都営"
# Toei's GTFS has no train types. A train that runs through stations is the line's fast service.
TOEI_KINDS = {"新宿線": ("急行", "各停"), "浅草線": ("エアポート快特", None)}
# Toei trip IDs read line, direction, hour, a two-digit running number, the letter of the car owner, one more.
TOEI_OWNERS = {
    "浅草線": {"T": "都営", "K": "京成", "H": "京急", "N": "北総"},
    "三田線": {"T": "都営", "K": "東急", "G": "相鉄"},
    "新宿線": {"T": "都営", "K": "京王"},
}
KIND = re.compile("特急|急行|快速")

Call = namedtuple("Call", "station stop arrive depart board exit headsign line")
Trip = namedtuple("Trip", "id service route calls")


class Numbers(dict):
    def __missing__(self, key):
        self[key] = number = len(self)
        return number


def seconds(value):
    # GTFS times pass 24:00:00 on the service day they started on.
    if not value:
        return None
    hours, minutes, rest = map(int, value.split(":"))
    return hours * 3600 + minutes * 60 + rest


def day(value):
    return date(int(value[:4]), int(value[4:6]), int(value[6:]))


def plain(name):
    name = re.sub(r"\(.*$", "", unicodedata.normalize("NFKC", name))
    return re.sub("(駅|停留場)$", "", name).replace("・", "").replace("ヶ", "ケ").strip()


def spellings(name):
    full = unicodedata.normalize("NFKC", name)
    return [plain(full)] + [plain(part) for part in re.split(r"[\s・]+", full)]


def heading(text):
    return re.sub(r"([（(][^（()）]*線[）)]|\s+行き)$", "", text)


class Network:
    def __init__(self, railmap, operator):
        self.lines = {key: name for key, owner, name in railmap["lines"] if owner == operator}
        self.near = defaultdict(dict)
        self.tracks = {}
        for line, a, b in railmap["hops"]:
            if line in self.lines:
                for start, end in ((a, b), (b, a)):
                    self.near[start].setdefault(end, []).append(line)
                    self.tracks[line, start, end] = f"{line}|{a}|{b}"
        self.names = defaultdict(set)
        self.parts = defaultdict(set)
        for station, name in railmap["stations"]:
            if station in self.near:
                self.names[plain(name)].add(station)
                for spelling in spellings(name):
                    self.parts[spelling].add(station)
        self.paths = {}

    def station(self, name):
        for spelling in filter(None, spellings(name)):
            for table in (self.names, self.parts):
                if len(table.get(spelling, ())) == 1:
                    return next(iter(table[spelling]))
        raise ValueError(f"unknown station {name}")

    def path(self, start, end):
        if (start, end) not in self.paths:
            self.paths[start, end] = self.shortest(start, end)
        return self.paths[start, end]

    def shortest(self, start, end):
        paths, seen = [(start,)], set()
        while paths:
            found = [path for path in paths if path[-1] == end]
            if len(found) > 1:
                raise ValueError(f"ambiguous path {start} {end}")
            if found:
                return found[0]
            seen.update(path[-1] for path in paths)
            paths = [path + (after,) for path in paths for after in self.near[path[-1]] if after not in seen]
        raise ValueError(f"no path {start} {end}")

    def follow(self, calls):
        line, out = None, []
        for here, after in zip(calls, calls[1:]):
            path = self.path(here.station, after.station)
            stops = [here] + [Call(s, s, None, None, False, False, "", None) for s in path[1:-1]]
            for stop, following in zip(stops, path[1:] or path):
                if following != stop.station:
                    options = self.near[stop.station][following]
                    line = line if line in options else min(options)
                out.append(stop._replace(line=line))
        out.append(calls[-1]._replace(line=line))
        first = next((call.line for call in out if call.line), None)
        if first is None:
            raise ValueError("trip without a line")
        return [call if call.line else call._replace(line=first) for call in out]


class Feed:
    def __init__(self, path, config, railmap):
        self.path = path
        self.config = config
        self.operator = config["operator"]
        self.network = Network(railmap, self.operator)
        with ZipFile(path) as archive:
            names = set(archive.namelist())
            files = [name + ".txt" for name in TABLES if name + ".txt" in names]
            if sum(archive.getinfo(name).file_size for name in files) > UNPACKED_LIMIT:
                raise ValueError("feed too large")
        info, = self.rows("feed_info")
        self.start = info["feed_start_date"]
        self.end = min(info["feed_end_date"], config.get("until", "9999-12-31").replace("-", ""))
        self.days = self.calendar()
        if not any(self.days.values()):
            raise ValueError("no service days")
        self.stops = {row["stop_id"]: row["stop_name"] for row in self.rows("stops")}
        self.routes = {row["route_id"]: row.get("route_long_name") or row.get("route_short_name") or ""
                       for row in self.rows("routes")}

    def rows(self, name):
        with ZipFile(self.path) as archive:
            if name + ".txt" not in archive.namelist():
                if name in ("calendar", "calendar_dates"):
                    return
                raise ValueError(f"missing {name}")
            with archive.open(name + ".txt") as raw:
                yield from csv.DictReader(io.TextIOWrapper(raw, encoding="utf-8-sig", newline=""))

    def calendar(self):
        first, last = day(self.start), day(self.end)
        if not 0 <= (last - first).days < DAYS_LIMIT:
            raise ValueError("feed period")
        weekly = list(self.rows("calendar"))
        changes = defaultdict(dict)
        for row in self.rows("calendar_dates"):
            changes[row["date"]][row["service_id"]] = row["exception_type"]
        withdrawn, holidays = ([(row["from"], row["to"]) for row in self.config.get(name, [])]
                               for name in ("withdrawn", "holidays"))
        running = defaultdict(set)
        for offset in range((last - first).days + 1):
            today = first + timedelta(days=offset)
            key, text = today.strftime("%Y%m%d"), today.isoformat()
            if any(start <= text <= end for start, end in withdrawn):
                continue
            weekday = 6 if any(start <= text <= end for start, end in holidays) else today.weekday()
            active = {rule["service_id"] for rule in weekly
                      if rule["start_date"] <= key <= rule["end_date"] and rule[WEEK[weekday]] == "1"}
            for service, change in changes[key].items():
                (active.add if change == "1" else active.discard)(service)
            for service in active:
                running[service].add(text)
        return running

    def trips(self):
        stations, times = {}, defaultdict(list)
        for row in self.rows("stop_times"):
            stop = row["stop_id"]
            if stop not in stations:
                name = self.stops[stop]
                stations[stop] = (stop, self.config.get("stations", {}).get(name) or self.network.station(name))
            stop, station = stations[stop]
            arrive, depart = seconds(row["arrival_time"]), seconds(row["departure_time"])
            times[row["trip_id"]].append((int(row["stop_sequence"]), Call(
                station, stop, depart if arrive is None else arrive, arrive if depart is None else depart,
                row.get("pickup_type") != "1", row.get("drop_off_type") != "1", row.get("stop_headsign") or "", None)))
        for row in self.rows("trips"):
            calls = [call for _, call in sorted(times.pop(row["trip_id"]), key=lambda item: item[0])]
            if any(call.depart is None and (call.board or call.exit) for call in calls):
                raise ValueError(f"missing time in {row['trip_id']}")
            if len(calls) < 2 or not self.days.get(row["service_id"]):
                continue
            named = row.get("trip_headsign") or self.stops[calls[-1].stop]
            calls = [call._replace(headsign=heading(call.headsign or named)) for call in calls]
            yield Trip(row["trip_id"], row["service_id"], self.routes[row["route_id"]], calls)
        if times:
            raise ValueError("stop_times without a trip")


def train_type(operator, trip, calls, lines):
    if operator != TOEI:
        found = KIND.search(trip.route)
        return found and found[0]
    fast, local = TOEI_KINDS.get(lines[calls[0].line], (None, None))
    return fast if any(not call.board and not call.exit for call in calls[1:-1]) else local


def train_number(operator, trip, line):
    owners = TOEI_OWNERS.get(line, {}) if operator == TOEI else {}
    found = re.fullmatch("..[0-9]{2}([0-9]{2}([A-Z])).", trip.id)
    return (found[1], owners[found[2]]) if found and found[2] in owners else (None, None)


def legs(calls, tracks):
    start, hops, previous = None, [], None
    for call in calls:
        if previous and previous.station != call.station:
            hops.append(tracks[previous.line, previous.station, call.station])
        previous = call
        if not call.board and not call.exit:
            continue
        if start:
            if call.arrive < start.depart:
                raise ValueError("time goes back")
            yield start, call, ",".join(hops)
        start, hops = call, []


def convert(feed, target):
    with closing(sqlite3.connect(target)) as db:
        db.executescript(SCHEMA)
        fill(feed, db)
        db.commit()


def fill(feed, db):
    insert = inserter(db)
    config, lines = feed.config, feed.network.lines
    codes, labels, nodes, paths = Numbers(), Numbers(), Numbers(), Numbers()
    services = {key: number for number, key in enumerate(sorted(k for k, v in feed.days.items() if v), 1)}
    runs = defaultdict(list)
    insert("sources", [(feed.operator, config["credit"], config["license"], feed.start, feed.end,
                        config["title"], config["page"], config.get("homepage"))])
    insert("days", ((text, services[key]) for key in services for text in sorted(feed.days[key])))
    for train, trip in enumerate(feed.trips(), 1):
        service = services[trip.service]
        calls = feed.network.follow(trip.calls)
        kind = trip.route if config.get("form") == "linkdata" else train_type(feed.operator, trip, calls, lines)
        number, owner = train_number(feed.operator, trip, lines[calls[0].line])
        insert("trains", [(train, number, owner, codes[calls[-1].station], calls[-1].arrive)])
        for here, after in zip(calls, calls[1:]):
            if here.board:
                insert("departures", [(codes[here.station], codes[here.line], service, here.depart,
                                       labels[here.headsign], codes[after.station],
                                       labels[kind] if kind else None, train)])
            if (here.line == after.line and here.station != after.station
                    and here.depart is not None and after.arrive is not None):
                runs[here.line, here.station, after.station].append(after.arrive - here.depart)
        for seq, (start, end, hops) in enumerate(legs(calls, feed.network.tracks)):
            a, b = (nodes[call.station, call.line, call.stop] for call in (start, end))
            insert("reach_legs", [(start.depart, train, seq, service, end.arrive, paths[a, b, hops],
                                   int(start.board), int(end.exit))])
    insert("runs", ((*key, sorted(times)[len(times) // 2]) for key, times in sorted(runs.items())))
    number_tables(insert, codes, labels, nodes, paths)


def inserter(db):
    columns = {table: len(db.execute(f"PRAGMA table_info({table})").fetchall())
               for table, in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    return lambda table, rows: db.executemany(
        f"INSERT INTO {table} VALUES({','.join('?' * columns[table])})", rows)


def number_tables(insert, codes, labels, nodes, paths):
    insert("codes", ((number, code) for code, number in codes.items()))
    insert("labels", ((number, text) for text, number in labels.items()))
    insert("reach_nodes", ((number, *node) for node, number in nodes.items()))
    insert("reach_paths", ((number, *path) for path, number in paths.items()))


def merge(parts, target):
    with closing(sqlite3.connect(target)) as db:
        db.executescript(SCHEMA)
        combine(parts, db)
        db.commit()
        db.execute("VACUUM")


def combine(parts, db):
    insert = inserter(db)
    codes, labels, nodes, paths = Numbers(), Numbers(), Numbers(), Numbers()
    services = trains = 0
    for part in parts:
        source = sqlite3.connect(part)
        read = source.execute
        code = {number: codes[text] for number, text in read("SELECT id,code FROM codes ORDER BY id")}
        label = {number: labels[text] for number, text in read("SELECT id,text FROM labels ORDER BY id")}
        label[None] = None
        node = {number: nodes[tuple(key)] for number, *key in read("SELECT * FROM reach_nodes ORDER BY id")}
        path = {number: paths[node[a], node[b], hops]
                for number, a, b, hops in read("SELECT * FROM reach_paths ORDER BY id")}
        insert("sources", read("SELECT * FROM sources"))
        insert("runs", read("SELECT * FROM runs"))
        insert("days", ((text, service + services) for text, service in read("SELECT * FROM days")))
        insert("trains", ((train + trains, number, owner, code[last], arrive)
                          for train, number, owner, last, arrive in read("SELECT * FROM trains")))
        insert("departures", (
            (code[station], code[line], service + services, time, label[text], code[after], label[kind], train + trains)
            for station, line, service, time, text, after, kind, train in read("SELECT * FROM departures")))
        insert("reach_legs", (
            (depart, train + trains, seq, service + services, arrive, path[leg], board, leave)
            for depart, train, seq, service, arrive, leg, board, leave in read("SELECT * FROM reach_legs")))
        services += read("SELECT max(service) FROM days").fetchone()[0]
        trains += read("SELECT max(id) FROM trains").fetchone()[0]
        source.close()
    number_tables(insert, codes, labels, nodes, paths)


def reach_lines(db, owners):
    read = db.execute
    sources = {operator: number for number, (operator,) in enumerate(read("SELECT operator FROM sources ORDER BY operator"))}
    yield from (("source", *row) for row in read("SELECT credit,license,page FROM sources ORDER BY operator"))
    yield from (("line", line, sources[owners[line]]) for line, in read("SELECT DISTINCT line FROM reach_nodes ORDER BY line"))
    yield from (("day", *row) for row in read("SELECT day,service FROM days ORDER BY day,service"))
    yield from (("node", *row) for row in read("SELECT station,line,stop FROM reach_nodes ORDER BY id"))
    yield from (("path", *row) for row in read("SELECT a,b,hops FROM reach_paths ORDER BY id"))
    yield from (("kind", *row) for row in read(
        "SELECT DISTINCT train,text FROM departures JOIN labels ON kind=id ORDER BY train,text"))
    yield from (("leg", *row) for row in read(
        "SELECT depart,arrive,train,path,service,board,exit FROM reach_legs ORDER BY depart,train,seq"))


def service_days(rows):
    days = defaultdict(set)
    for text, service in rows:
        days[text].add(service)
    return {text: frozenset(services) for text, services in days.items()}


def published(db, lines):
    services = defaultdict(Counter)
    marks = ",".join("?" * len(lines))
    for service, station, time, count in db.execute(f"""
            SELECT service, station.code, time, count(*) FROM departures
            JOIN codes station ON station.id=station JOIN codes line ON line.id=line
            WHERE line.code IN ({marks}) GROUP BY 1,2,3""", sorted(lines)):
        services[service][station, time] = count
    days = service_days(row for row in db.execute("SELECT day,service FROM days") if row[1] in services)
    return services, days


def compare(feed, db):
    want = defaultdict(Counter)
    for trip in feed.trips():
        for call in trip.calls[:-1]:
            if call.board:
                want[trip.service][call.station, call.depart] += 1
    want_days = service_days((text, key) for key in want for text in feed.days[key])
    got, got_days = published(db, feed.network.lines)
    if not want_days or want_days.keys() != got_days.keys():
        raise ValueError("service days differ")
    for ours, theirs in {(want_days[text], got_days[text]) for text in want_days}:
        source = sum((want[key] for key in ours), Counter())
        file = sum((got[key] for key in theirs), Counter())
        if source != file:
            raise ValueError(f"departures differ missing={sum((source - file).values())} "
                             f"added={sum((file - source).values())}")


def usual(db, lines):
    services, days = published(db, lines)
    totals = {key: sum(counts.values()) for key, counts in services.items()}
    return median([sum(totals[key] for key in active) for active in days.values()] or [0])
