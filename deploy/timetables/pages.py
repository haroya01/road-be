import re
import unicodedata
from collections import defaultdict
from functools import lru_cache
from html.parser import HTMLParser

from boards import UNMARKED, Board, link, minutes
from convert import plain
from runs import Call, Run

TITLE = re.compile(r"\S+線(\S+?)駅時刻表\(([A-Z])([0-9]{2})\)")
TOWARDS = re.compile(r"(\S+)方面")
PARTS = {"平日": "平日", "土曜日・日曜日・祝日": "土休"}
HOUR = re.compile("([0-9]{1,2})時")
MINUTES = re.compile(r"(?:[0-5][0-9](?:※[0-9])?(?:\s+|$))+")
NOTE = re.compile(r"(※[0-9])\s*(\S+?)行き")
HEADINGS = ("h1", "h2", "h3")
SIZE = 512 * 1024


def text(value):
    return re.sub(r"\s+", " ", unicodedata.normalize("NFKC", value)).strip()


class Reader(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.parts = []
        self.open = None
        self.row = None
        self.words = []

    def handle_starttag(self, tag, attrs):
        if tag == "tr":
            self.row = []
        elif tag in ("th", "td") and self.row is not None or tag in HEADINGS or tag == "p" and self.open is None:
            self.open, self.words = tag, []

    def handle_endtag(self, tag):
        if tag == "tr" and self.row is not None:
            self.parts.append(("row", self.row))
            self.row = None
        elif tag == self.open:
            found = text("".join(self.words))
            if tag in ("th", "td"):
                self.row.append(found)
            else:
                self.parts.append((tag, found))
            self.open = None

    def handle_data(self, data):
        if self.open:
            self.words.append(data)


# One page holds one station of one line: a heading for each way, under it a table for each kind of day with the
# hour in front of its minutes. A mark behind a minute is a train that turns back early, named under the table.
def read(content):
    if len(content) > SIZE:
        raise ValueError("page size")
    reader = Reader()
    reader.feed(content.decode("utf-8"))
    title = next((TITLE.fullmatch(found) for tag, found in reader.parts if tag == "h1"), None)
    if not title:
        raise ValueError("page title")
    name, letter, number = title[1], title[2], int(title[3])
    found, towards, service = {}, None, None
    for tag, value in reader.parts:
        if tag == "h2":
            way = TOWARDS.fullmatch(value)
            towards, service = way and way[1], None
        elif tag == "h3" and towards:
            if value not in PARTS:
                raise ValueError(f"page {letter}{number:02} days {value}")
            service = PARTS[value]
            if service in found.setdefault(towards, Board(f"{letter}{number:02}", name, {}, {})).departures:
                raise ValueError(f"page {letter}{number:02} {towards} {service} twice")
            found[towards].departures[service] = []
        elif tag == "row" and service:
            if len(value) != 2 or not HOUR.fullmatch(value[0]) or value[1] and not MINUTES.fullmatch(value[1]):
                raise ValueError(f"page {letter}{number:02} row {value}")
            hour = int(HOUR.fullmatch(value[0])[1])
            hour += 24 if hour < 4 else 0
            found[towards].departures[service] += [
                (hour * 60 + int(minute[:2]), minute[2:] or UNMARKED) for minute in value[1].split()]
        elif tag == "p" and service and NOTE.fullmatch(value):
            mark, head = NOTE.fullmatch(value).groups()
            found[towards].heads[mark] = head
    for towards, board in found.items():
        if set(board.departures) != set(PARTS.values()) or not all(board.departures.values()):
            raise ValueError(f"page {board.code} {towards} days")
        for service, times in board.departures.items():
            if times != sorted(times, key=lambda item: item[0]) or len({time for time, _ in times}) != len(times):
                raise ValueError(f"page {board.code} {towards} {service} order")
            if {mark for _, mark in times} - {UNMARKED} - board.heads.keys():
                raise ValueError(f"page {board.code} {towards} {service} marks")
    if not found:
        raise ValueError(f"page {letter}{number:02} without a table")
    return letter, number, found


def collect(paths):
    lines = defaultdict(dict)
    for path in paths:
        letter, number, found = read(path.read_bytes())
        if number in lines[letter]:
            raise ValueError(f"page {letter}{number:02} twice")
        lines[letter][number] = found
    for letter, stations in lines.items():
        if sorted(stations) != list(range(1, len(stations) + 1)) or len(stations) < 2:
            raise ValueError(f"line {letter} pages")
    return lines


# One way along one line: the stations are numbered from one end to the other, and every train calls at each.
class Way:
    def __init__(self, letter, stations, step):
        self.letter = letter
        self.step = step
        self.last = max(stations)
        self.names = {(letter, number): next(iter(found.values())).name for number, found in stations.items()}
        self.end = self.names[letter, self.last if step > 0 else 1]
        self.boards = {(letter, number): found[towards] for number, found in stations.items()
                       for towards in found if plain(towards) == plain(self.end)}
        if self.boards.keys() != self.names.keys() - {(letter, self.last if step > 0 else 1)}:
            raise ValueError(f"line {letter} towards {self.end}")

    def after(self, stop, head):
        number = stop[1] + self.step
        return (self.letter, number) if 1 <= number <= self.last else None

    def head(self, stop, mark):
        return self.end if mark == UNMARKED else self.boards[stop].heads[mark]

    def ends(self, stop, head):
        return plain(head) == plain(self.names[stop])

    def departures(self, service):
        for stop, board in self.boards.items():
            for time, mark in board.departures[service]:
                head = self.head(stop, mark)
                if not any(plain(head) == plain(name) for name in self.names.values()):
                    raise ValueError(f"line {self.letter} towards {head}")
                yield time, stop, head, self.after(stop, head)


def runs(paths):
    for letter, stations in sorted(collect(paths).items()):
        ways = {step: Way(letter, stations, step) for step in (1, -1)}
        if sum(len(found) for found in stations.values()) != sum(len(way.boards) for way in ways.values()):
            raise ValueError(f"line {letter} ways")
        seen = {step: defaultdict(set) for step in ways}
        for step, way in ways.items():
            for time, stop, _, _ in way.departures("平日"):
                seen[step][stop].add(time)
        for step, way in ways.items():
            long = lru_cache(None)(minutes(seen[step], minutes(seen[-step], None)))
            for service in PARTS.values():
                trains, lost = link(way, service, long)
                if lost:
                    raise ValueError(f"{len(lost)} trains lost {letter} {way.end} {service}")
                for number, train in enumerate(trains, 1):
                    calls = [Call(way.names[stop], time * 60, time * 60, head) for stop, time, head, _, _ in train]
                    end, arrive = train[-1][3:]
                    if not way.ends(end, train[-1][2]):
                        raise ValueError(f"train cut short {letter} {way.end} {service} {way.names[end]}")
                    calls.append(Call(way.names[end], arrive * 60, arrive * 60))
                    yield Run(f"{letter}-{way.end}-{service}-{number}", service, train[-1][2], calls)
