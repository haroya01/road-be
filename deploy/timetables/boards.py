import re
import unicodedata
from collections import defaultdict, namedtuple
from functools import lru_cache
from zipfile import ZipFile

import workbook
from convert import plain
from runs import Call, Run

PARTS = {"平日": "平日", "土曜・日曜・休日": "土休"}
CODE = re.compile("([A-Z])([0-9]{2})")
TITLE = re.compile(r"(\S+?)駅?\s*[（(].*方面.*[）)]")
UNMARKED = "無印"
LONGEST = 8
LATE = 6

# Each sheet runs one way along its stations' numbers. The harbour line joins the loop at its first station,
# whose board it shares.
UP, DOWN = "上り", "下り"
WAYS = {("H", UP): -1, ("H", DOWN): 1, ("T", UP): -1, ("T", DOWN): 1, ("S", UP): -1, ("S", DOWN): 1,
        ("K", UP): -1, ("K", DOWN): 1, ("M", UP): 1, ("M", DOWN): -1, ("E", UP): -1, ("E", DOWN): 1}
LOOP, BRANCH, JOIN, HARBOUR = "M", "E", ("M", 1), "名古屋港"

Board = namedtuple("Board", "code name heads departures")


def text(value):
    return unicodedata.normalize("NFKC", value).strip() if isinstance(value, str) else ""


# One file holds one station: a sheet to a direction, the hour in front of its minutes, and before a minute
# a letter for where that train goes, explained at the foot.
def read(book, code):
    for sheet, rows in book.items():
        top = next((i for i, row in enumerate(rows) if set(PARTS) <= {text(cell) for cell in row}), None)
        if top is None:
            raise ValueError(f"board {code} {sheet}")
        title = next(found[1] for row in rows[:top] for cell in row if (found := TITLE.search(text(cell))))
        end = next((i for i, row in enumerate(rows) if "備考" in map(text, row)), len(rows))
        marks = [note for row in rows[end:] for cell in row for note in re.findall(r"(\S+?)(?:…|\.{3})(\S+)", text(cell))]
        heads = {mark: re.sub("行$", "", head) for mark, head in marks}
        edges = sorted((i, PARTS[text(cell)]) for i, cell in enumerate(rows[top]) if text(cell) in PARTS)
        departures = defaultdict(list)
        for (start, service), stop in zip(edges, [edges[1][0], len(rows[top])]):
            hour = None
            for row in rows[top + 1:end]:
                mark = UNMARKED
                for cell in row[start:stop]:
                    if isinstance(cell, float):
                        hour = int(cell) + (24 if cell < 4 else 0)
                    elif re.fullmatch("[0-5][0-9]", text(cell)):
                        departures[service].append((hour * 60 + int(text(cell)), mark))
                        mark = UNMARKED
                    elif text(cell):
                        mark = text(cell)
            if departures[service] != sorted(departures[service], key=lambda item: item[0]):
                raise ValueError(f"board {code} {sheet} order")
        if any(departures.values()):
            yield sheet, Board(code, title, heads, dict(departures))


def code_of(item):
    name = item.filename if item.flag_bits & 0x800 else item.filename.encode("cp437").decode("cp932")
    code = CODE.search(unicodedata.normalize("NFKC", name.rsplit("/", 1)[-1]))
    if not code or not name.endswith(".xlsx") or item.file_size > 4 * 1024 * 1024:
        raise ValueError(f"file {name}")
    return code


def letters(path):
    with ZipFile(path) as archive:
        return {code_of(item)[1] for item in archive.infolist() if not item.is_dir()}


def collect(paths):
    found = defaultdict(dict)
    for path in paths:
        with ZipFile(path) as archive:
            for item in archive.infolist():
                if item.is_dir():
                    continue
                code = code_of(item)
                for sheet, board in read(workbook.read(archive.read(item)), code[0]):
                    if (code[1], sheet) not in WAYS:
                        raise ValueError(f"board {code[0]} {sheet}")
                    found[code[1], sheet][int(code[2])] = board
    return found


class Way:
    def __init__(self, boards, sheet):
        self.sheet = sheet
        self.boards = {(letter, number): board for (letter, side), line in boards.items() if side == sheet
                       for number, board in line.items() if (letter, number) != (BRANCH, 1)}
        self.names = {(letter, number): board.name for (letter, _), line in boards.items() for number, board in line.items()}
        self.last = {letter: max(number for other, number in self.names if other == letter) for letter, _ in self.names}

    def after(self, stop, head):
        letter, number = stop
        step = WAYS[letter, self.sheet]
        if letter == LOOP:
            if stop == JOIN and self.sheet == DOWN and head == HARBOUR:
                return BRANCH, 2
            return letter, (number - 1 + step) % self.last[letter] + 1
        if letter == BRANCH and number + step == 1:
            return JOIN
        return (letter, number + step) if 1 <= number + step <= self.last[letter] else None

    def head(self, stop, mark):
        given = self.boards[stop].heads.get(mark.strip("*"))
        if given:
            return given
        letter = stop[0]
        if mark != UNMARKED or letter == LOOP:
            raise ValueError(f"mark {self.names[stop]} {mark}")
        return self.names[letter, 1 if WAYS[letter, self.sheet] < 0 else self.last[letter]]

    def ends(self, stop, head):
        return plain(head) == plain(self.names[stop])

    def departures(self, service):
        for stop, board in self.boards.items():
            for time, mark in board.departures.get(service, []):
                head = self.head(stop, mark)
                following = self.after(stop, head)
                if following:
                    yield time, stop, head, following


# How long a hop takes is the shift that lays the most departures of one station over those of the next.
def minutes(times, back):
    def shift(here, there):
        met = [sum(time + long in times[there] for time in times[here]) for long in range(1, LONGEST + 1)]
        if there not in times or max(met) * 2 <= len(times[here]):
            return None
        # Trains every five minutes fit a shift of two as well as of seven.
        return next(long for long, count in enumerate(met, 1) if count >= max(met) * 0.9)
    return lambda here, there: shift(here, there) or (back and back(there, here)) or 2


# Trains call everywhere and never pass each other, so a departure belongs to the first train due there under
# its name. A loop train takes on its last destination on the way round.
def link(way, service, long):
    due, trains = defaultdict(list), []
    for time, stop, head, following in sorted(way.departures(service)):
        ready = [item for item in due[stop] if item[0] - 1 <= time <= item[0] + LATE]
        same = [item for item in ready if item[2] == head] or [
            item for item in ready if stop[0] == LOOP and "回り" in item[2] and abs(item[0] - time) <= 1]
        if same:
            item = min(same)
            due[stop].remove(item)
            train = item[1]
        else:
            train = len(trains)
            trains.append([])
        arrive = time + long(stop, following)
        trains[train].append((stop, time, head, following, arrive))
        if not way.ends(following, head) and following in way.boards and way.after(following, head):
            due[following].append((arrive, train, head))
    return trains, [(stop, *item) for stop, items in due.items() for item in items]


# The trains of a line with days of its own are kept apart by its letter.
def runs(paths, apart=()):
    boards = collect(paths)
    if {LOOP, BRANCH} & set(apart):
        raise ValueError("lines sharing trains")
    if boards.keys() != WAYS.keys():
        raise ValueError("missing boards")
    ways = {sheet: Way(boards, sheet) for sheet in (UP, DOWN)}
    seen = {sheet: defaultdict(set) for sheet in ways}
    for sheet, way in ways.items():
        for time, stop, _, _ in way.departures("平日"):
            seen[sheet][stop].add(time)
    for sheet, way in ways.items():
        long = lru_cache(None)(minutes(seen[sheet], minutes(seen[DOWN if sheet == UP else UP], None)))
        for service in PARTS.values():
            trains, lost = link(way, service, long)
            if lost:
                raise ValueError(f"{len(lost)} trains lost {sheet} {service}")
            for number, train in enumerate(trains, 1):
                calls = [Call(way.names[stop], time * 60, time * 60, head) for stop, time, head, _, _ in train]
                end, arrive = train[-1][3:]
                letter = train[0][0][0]
                calls.append(Call(way.names[end], arrive * 60, arrive * 60))
                yield Run(f"{sheet}-{service}-{number}", service + letter * (letter in apart), train[-1][2], calls)
