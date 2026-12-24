import csv
import io
import re
from zipfile import ZIP_DEFLATED, ZipFile

import boards
import workbook
from convert import plain
from runs import Call, Run

SHEET = re.compile(r"\((平日|土曜|休日)\s+\S+方面\)")
WEEKS = {"平日": "1,1,1,1,1,0,0", "土曜": "0,0,0,0,0,1,0", "休日": "0,0,0,0,0,0,1", "土休": "0,0,0,0,0,1,1"}
PLANS = ({"平日", "土曜", "休日"}, {"平日", "土休"})
HEADS = ("始発", "行先", "乗り入れ")
FIRST = 2
MORNING = 4 * 3600
DAY = 24 * 3600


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
    for written, _, *cells in stops:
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
            out[-1] = out[-1]._replace(depart=time)
        else:
            out.append(Call(name, time, time))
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


def part_of_day(text):
    if not text:
        return None
    if not re.fullmatch("[0-9]{1,2}:[0-5][0-9]", text):
        raise ValueError(f"cell {text}")
    hours, minutes = map(int, text.split(":"))
    return (hours % 24 * 60 + minutes) / 1440


def pack(paths, config, target):
    trains = []
    if config.get("form") == "boards":
        trains += boards.runs(paths)
    elif config.get("form") == "rows":
        for number, (file, path) in enumerate(zip(config["files"], paths), 1):
            trains += rowed(path, number, file["service"], config.get("beyond", ()))
    else:
        for number, (file, path) in enumerate(zip(config["files"], paths), 1):
            trains += listed(path, number, file["service"]) if "service" in file else runs(workbook.read(path.read_bytes()))
    services = {run.service for run in trains}
    if services not in PLANS:
        raise ValueError("service days")
    start, end = config["from"].replace("-", ""), config["until"].replace("-", "")
    names = sorted({call.station for run in trains for call in run.calls})
    tables = {
        "feed_info": [("feed_start_date", "feed_end_date"), (start, end)],
        "calendar": [("service_id", *"monday tuesday wednesday thursday friday saturday sunday".split(),
                      "start_date", "end_date"),
                     *((key, *WEEKS[key].split(","), start, end) for key in sorted(services))],
        "stops": [("stop_id", "stop_name"), *((name, name) for name in names)],
        "routes": [("route_id", "route_short_name", "route_long_name"), ("1", "", "")],
        "trips": [("route_id", "service_id", "trip_id", "trip_headsign"),
                  *(("1", run.service, run.id, run.head) for run in trains)],
        "stop_times": [("trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence", "stop_headsign"),
                       *((run.id, clock(call.arrive), clock(call.depart), call.station, number, call.head)
                         for run in trains for number, call in enumerate(run.calls, 1))],
    }
    with ZipFile(target, "w", ZIP_DEFLATED) as archive:
        for name, rows in tables.items():
            text = io.StringIO()
            csv.writer(text).writerows(rows)
            archive.writestr(name + ".txt", text.getvalue())
