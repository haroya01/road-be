import csv
import io
import re
import unicodedata
from datetime import date, timedelta
from zipfile import ZIP_DEFLATED, ZipFile

import boards
import pages
import workbook
from convert import plain
from runs import Call, Run

SHEET = re.compile(r"\((平日|土曜|休日)\s+\S+方面\)")
WEEKS = {"平日": "1,1,1,1,1,0,0", "土曜": "0,0,0,0,0,1,0", "休日": "0,0,0,0,0,0,1", "土休": "0,0,0,0,0,1,1",
         "毎日": "1,1,1,1,1,1,1", "平土": "1,1,1,1,1,1,0"}
PLANS = ({"平日", "土曜", "休日"}, {"平日", "土休"}, {"毎日", "平日", "土休"}, {"毎日", "平日", "平土"})
HEADS = ("始発", "行先", "乗り入れ")
FIRST = 2
MORNING = 4 * 3600
ROUTES = ("２", "５")
DAY = 24 * 3600
LINKED = ("#property", "列車番号", "行き先", "種別", "備考", "列車種別", "始発~行先")
# Trains run on no fixed days are left out, and so are through trains the other railway's sheet gives in full.
KINDS = re.compile("(普通|区間急行|急行)|(快速)?電(?:\\(.*\\))?|相直電")
NOTES = ((r"|福井駅経由|区間急行\(.*\)|(快速)?電", "毎日"), (r"運転日注意|相直電", None),
         (r"(福井駅経由、)?土休日及び12/29~1/3運休(\(.*\))?|平日は.*|電\(土・日・祝・振休・年末年始 運休\)", "平日"),
         (r"土休日及び12/29~1/3は.*", "土休"), (r"(快速)?電\(日・祝・振休・年末年始 運休\)", "平土"))


def clock(value):
    return "%02d:%02d:%02d" % (value // 3600, value // 60 % 60, value % 60)


# A sheet lists one train to a column, its stations downwards, and starts over lower down for the later hours.
def blocks(rows):
    starts = [i for i, row in enumerate(rows) if row[0] == HEADS[0]]
    if not starts:
        raise ValueError("sheet without trains")
    for start in starts:
        if tuple(row[0] for row in rows[start:start + 3]) != HEADS:
            raise ValueError("sheet heads")
        end = start + 3
        while end < len(rows) and rows[end][0] and rows[end][1] in ("発", "着"):
            end += 1
        yield rows[start], rows[start + 1], rows[start + 2], rows[start + 3:end]


def calls(stops, column):
    out, last, late = [], None, 0
    for written, kind, *cells in stops:
        name = plain(written)
        value = cells[column - FIRST]
        if value is None or value == "":
            continue
        if not isinstance(value, float) or not 0 <= value < 2:
            raise ValueError(f"time at {name}")
        time = round(value * DAY) % DAY + late
        if last is None and time < MORNING or last is not None and time < last - DAY // 2:
            late = DAY
            time += DAY
        if last is not None and time < last:
            raise ValueError(f"time goes back at {name}")
        last = time
        if out and out[-1].station == name:
            out[-1] = out[-1]._replace(depart=time, board=True)
        else:
            # An arrival alone says nothing of when the train leaves.
            out.append(Call(name, time, time, board=kind != "着"))
    return out


def runs(sheets):
    for title, rows in sheets.items():
        found = SHEET.fullmatch(title)
        if not found:
            raise ValueError(f"sheet {title}")
        for part, (origins, ends, through, stops) in enumerate(blocks(rows)):
            for column in range(FIRST, len(origins)):
                origin, head, passes = origins[column], ends[column], through[column]
                line = calls(stops, column)
                if not (origin or head or line):
                    continue
                if not origin or not head or len(line) < 2:
                    raise ValueError(f"train {title} {part} {column}")
                # Only a train from or to another railway starts or ends beyond these stations.
                if not passes and (line[0].station, line[-1].station) != (plain(origin), plain(head)):
                    raise ValueError(f"train {title} {part} {column} {origin} {head}")
                yield Run(f"{title.strip('()')}-{part + 1}-{column - 1}".replace("\u3000", "-"), found[1], head, line)


# A plain list is one half of one sheet: where each train starts, where it goes, then its time at each station.
def listed(path, number, service):
    origins, ends, *rows = csv.reader(io.StringIO(path.read_bytes().decode("cp932")))
    stops = [(row[0].strip(), "発", *(part_of_day(cell.strip()) for cell in row[1:])) for row in rows if row and row[0].strip()]
    width = len(stops[0])
    if any(len(stop) != width for stop in stops) or not len(origins) == len(ends) == width - 1:
        raise ValueError(f"list {number} columns")
    for column in range(FIRST, width):
        line = calls(stops, column)
        origin, head = origins[column - 1].strip(), ends[column - 1].strip()
        if not (origin or head or line):
            continue
        if len(line) < 2 or (line[0].station, line[-1].station) != (plain(origin), plain(head)):
            raise ValueError(f"list {number} train {column - 1} {origin} {head}")
        yield Run(f"{service}-{number}-{column - 1}", service, head, line)


# The same turned on its side: under a title or two, one train to a row. Trains from another railway keep
# only the stations of this one.
def rowed(path, number, service, beyond):
    content = path.read_bytes()
    try:
        text = content.decode("utf-8-sig")
    except UnicodeDecodeError:
        text = content.decode("cp932")
    rows = [[cell.strip() for cell in row] for row in csv.reader(io.StringIO(text))]
    top = next((i for i, row in enumerate(rows) if row and row[0].startswith("行先")), None)
    if top is None or rows[top][1] != "始発":
        raise ValueError(f"rows {number} heads")
    names = rows[top][FIRST:]
    for column, row in enumerate(rows[top + 1:], 1):
        if not any(row):
            continue
        if len(row) != len(rows[top]):
            raise ValueError(f"rows {number} columns")
        head, origin, *cells = row
        own = [(name, "発", part_of_day(cell)) for name, cell in zip(names, cells) if name not in beyond]
        line = calls([(name, kind, None, value) for name, kind, value in own], FIRST + 1)
        if len(line) < 2 or any(end not in beyond and call.station != plain(end)
                                for call, end in ((line[0], origin), (line[-1], head))):
            raise ValueError(f"rows {number} train {column} {origin} {head}")
        yield Run(f"{service}-{number}-{column}", service, head, line)


# Hakodate's trams, one to a row: a route number or the first letter of where the tram starts, a short form of where
# it goes, then its time at each stop. The stops are named along the top.
def marked(path, number, service):
    heads, *rows = [[cell.strip() for cell in row] for row in csv.reader(io.StringIO(path.read_bytes().decode("cp932")))]
    names = heads[1:]
    if heads[0] or not all(names):
        raise ValueError(f"trams {number} heads")
    for place, row in enumerate(rows, 1):
        if not any(row):
            continue
        if len(row) != len(heads):
            raise ValueError(f"trams {number} columns")
        mark, _, short = row[0].rpartition("\u3000")
        line = calls([(name, "発", None, part_of_day(cell)) for name, cell in zip(names, row[1:])], FIRST + 1)
        named = [name.partition("(")[0] for name, cell in zip(names, row[1:]) if cell]
        if len(line) < 2 or not short or short not in named[-1] or mark not in ROUTES and mark not in named[0]:
            raise ValueError(f"trams {number} tram {place} {row[0]}")
        yield Run(f"{service}-{number}-{place}", service, named[-1], line)


def cell_text(value):
    if isinstance(value, float):
        return "%d:%02d" % divmod(round(value * 1440), 60) if value < 2 else f"{value:g}"
    return unicodedata.normalize("NFKC", value or "").strip()


def train_kind(text):
    found = KINDS.fullmatch(text)
    if not found:
        raise ValueError(f"train type {text}")
    return found[1] or found[2] or "普通"


def usual_days(note):
    for form, service in NOTES:
        if re.fullmatch(form, note):
            return service
    raise ValueError(f"note {note}")


# LinkData tables: named columns, one train to a row, the days it runs in words. "fixes" mend single cells while they
# still read as they did, "running" overrules the days of a train.
def linked(path, number, file, beyond):
    sheet, = workbook.read(path.read_bytes()).values()
    rows = [[cell_text(cell) for cell in row] for row in sheet]
    top = next((i for i, row in enumerate(rows) if row[0] == LINKED[0]), None)
    if top is None or LINKED[1] not in rows[top]:
        raise ValueError(f"table {number} heads")
    names, running, met = rows[top], file.get("running", {}), set()
    for place, cells in enumerate(rows[top + 1:], 1):
        if cells[0].startswith("#") or not any(cells):
            continue
        row = dict(zip(names, cells))
        train = row["列車番号"]
        for fixed, name, old, new in file.get("fixes", ()):
            if (fixed, old) == (train, row.get(name)):
                row[name] = new
        ends = row.get("始発~行先") or "~" + row["行き先"]
        note = row["備考"] if "備考" in row else row["列車種別"]
        key = next((key for key in (f"{train} {ends.split('~')[1]}", train) if key in running), None)
        met.add(key)
        service = running[key] if key else usual_days(note)
        if service is None:
            continue
        grade = train_kind(row.get("種別") or row["列車種別"])
        stops = [(*name.partition("_")[::2], None if row[name] in ("→", "←止") else part_of_day(row[name]))
                 for name in names if name not in LINKED]
        line = calls([(name, kind, None, time) for name, kind, time in stops if name not in beyond], FIRST + 1)
        if len(line) < 2 and any(time is not None for name, _, time in stops if name in beyond):
            continue
        origin, head = (re.sub(r"^駅経由|\(.*$", "", end) for end in ends.split("~"))
        if len(line) < 2 or any(end not in beyond and plain(end) not in call.station and call.station not in plain(end)
                                for call, end in ((line[0], origin), (line[-1], head))):
            raise ValueError(f"table {number} train {train} {ends}")
        # The table and its headings shorten different names.
        if head not in beyond:
            head = max([head] + [name for name, _, _ in stops if plain(name) == line[-1].station], key=len)
        yield Run(f"{service}-{number}-{place}", service, head, line, grade)
        part = re.search(r"運休\(.+-(.+)間\)$", note)
        if part and not key:
            start = [call.station for call in line].index(plain(part[1]))
            yield Run(f"土休-{number}-{place}", "土休", head, line[start:], grade)
    if running.keys() - met:
        raise ValueError(f"table {number} without {sorted(running.keys() - met)}")


def part_of_day(text):
    if not text:
        return None
    if not re.fullmatch("[0-9]{1,2}:[0-5][0-9]", text):
        raise ValueError(f"cell {text}")
    hours, minutes = map(int, text.split(":"))
    return (hours % 24 * 60 + minutes) / 1440


def every(first, last):
    first, last = date.fromisoformat(first), date.fromisoformat(last)
    return [(first + timedelta(days)).strftime("%Y%m%d") for days in range((last - first).days + 1)]


def pack(paths, config, target):
    trains, apart = [], {}
    if config.get("form") == "boards":
        for file, path in zip(config["files"], paths):
            if "withdrawn" in file:
                apart.update(dict.fromkeys(boards.letters(path), file["withdrawn"]))
        trains += boards.runs(paths, apart)
    elif config.get("form") == "rows":
        for number, (file, path) in enumerate(zip(config["files"], paths), 1):
            trains += rowed(path, number, file["service"], config.get("beyond", ()))
    elif config.get("form") == "marks":
        for number, (file, path) in enumerate(zip(config["files"], paths), 1):
            trains += marked(path, number, file["service"])
    elif config.get("form") == "pages":
        trains += pages.runs(paths)
    elif config.get("form") == "linkdata":
        for number, (file, path) in enumerate(zip(config["files"], paths), 1):
            trains += linked(path, number, file, config.get("beyond", ()))
    else:
        for number, (file, path) in enumerate(zip(config["files"], paths), 1):
            trains += listed(path, number, file["service"]) if "service" in file else runs(workbook.read(path.read_bytes()))
    services = {run.service for run in trains}
    if {key[:2] for key in services} not in PLANS:
        raise ValueError("service days")
    start, end = config["from"].replace("-", ""), config["until"].replace("-", "")
    kinds = {kind: str(number) for number, kind in enumerate(sorted({run.kind for run in trains}), 1)}
    names = sorted({call.station for run in trains for call in run.calls})
    tables = {
        "feed_info": [("feed_start_date", "feed_end_date"), (start, end)],
        "calendar": [("service_id", *"monday tuesday wednesday thursday friday saturday sunday".split(),
                      "start_date", "end_date"),
                     *((key, *WEEKS[key[:2]].split(","), start, end) for key in sorted(services))],
        "calendar_dates": [("service_id", "date", "exception_type"),
                           *((key, day, "2") for key in sorted(services) for row in apart.get(key[2:], ())
                             for day in every(row["from"], row["to"]))],
        "stops": [("stop_id", "stop_name"), *((name, name) for name in names)],
        "routes": [("route_id", "route_short_name", "route_long_name"),
                   *((number, "", kind) for kind, number in kinds.items())],
        "trips": [("route_id", "service_id", "trip_id", "trip_headsign"),
                  *((kinds[run.kind], run.service, run.id, run.head) for run in trains)],
        "stop_times": [("trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence", "stop_headsign", "pickup_type"),
                       *((run.id, clock(call.arrive), clock(call.depart), call.station, number, call.head,
                          "" if call.board else "1")
                         for run in trains for number, call in enumerate(run.calls, 1))],
    }
    with ZipFile(target, "w", ZIP_DEFLATED) as archive:
        for name, rows in tables.items():
            text = io.StringIO()
            csv.writer(text).writerows(rows)
            archive.writestr(name + ".txt", text.getvalue())
