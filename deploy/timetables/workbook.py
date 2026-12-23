import re
import struct
import xml.etree.ElementTree as ElementTree
from zipfile import ZipFile

MAIN = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
LINK = "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id"
CELLS_LIMIT = 400_000


def read(path):
    with path.open("rb") as file:
        mark = file.read(8)
    if mark[:4] == b"PK\x03\x04":
        return modern(path)
    if mark == b"\xd0\xcf\x11\xe0\xa1\xb1\x1a\xe1":
        return legacy(path.read_bytes())
    raise ValueError("not a workbook")


def table(cells):
    if len(cells) > CELLS_LIMIT:
        raise ValueError("workbook too large")
    height = max((row for row, _ in cells), default=-1) + 1
    width = max((column for _, column in cells), default=-1) + 1
    if height * width > CELLS_LIMIT:
        raise ValueError("workbook too large")
    return [[cells.get((row, column)) for column in range(width)] for row in range(height)]


def modern(path):
    with ZipFile(path) as archive:
        def parse(name):
            if archive.getinfo(name).file_size > 32 * 1024 * 1024:
                raise ValueError("workbook too large")
            text = archive.read(name)
            if b"<!DOCTYPE" in text:
                raise ValueError("workbook with a document type")
            return ElementTree.fromstring(text)

        def words(item):
            return "".join(text.text or "" for part in [item, *item.findall(MAIN + "r")] for text in part.findall(MAIN + "t"))

        shared = []
        if "xl/sharedStrings.xml" in archive.namelist():
            shared = [words(item) for item in parse("xl/sharedStrings.xml").findall(MAIN + "si")]
        places = {link.get("Id"): link.get("Target") for link in parse("xl/_rels/workbook.xml.rels")}
        sheets = {}
        for sheet in parse("xl/workbook.xml").iter(MAIN + "sheet"):
            place = places[sheet.get(LINK)]
            cells = {}
            for cell in parse(place.lstrip("/") if place.startswith("/") else "xl/" + place).iter(MAIN + "c"):
                kind, value = cell.get("t"), cell.find(MAIN + "v")
                if kind == "inlineStr":
                    content = words(cell.find(MAIN + "is"))
                elif value is None or not value.text:
                    continue
                elif kind == "s":
                    content = shared[int(value.text)]
                elif kind in ("str", "e", "b"):
                    content = value.text
                else:
                    content = float(value.text)
                letters, number = re.fullmatch("([A-Z]+)([0-9]+)", cell.get("r")).groups()
                column = 0
                for letter in letters:
                    column = column * 26 + ord(letter) - 64
                cells[int(number) - 1, column - 1] = content
            sheets[sheet.get("name")] = table(cells)
        return sheets


# The compound file that holds an Excel 97 workbook: sectors chained through an allocation table.
def stream(data, wanted):
    size, small = 1 << struct.unpack_from("<H", data, 30)[0], 1 << struct.unpack_from("<H", data, 32)[0]
    first, _, cutoff, short, _, spread, _ = struct.unpack_from("<7I", data, 48)
    end = 0xFFFFFFFA

    def sector(number):
        return data[(number + 1) * size:(number + 2) * size]

    blocks = [number for number in struct.unpack_from("<109I", data, 76) if number < end]
    seen = set()
    while spread < end and spread not in seen:
        seen.add(spread)
        *more, spread = struct.unpack(f"<{size // 4}I", sector(spread))
        blocks += [number for number in more if number < end]
    chain = [link for number in blocks for link in struct.unpack(f"<{size // 4}I", sector(number))]

    def follow(start, links, piece):
        parts, met = [], set()
        while start < end:
            if start in met:
                raise ValueError("broken workbook")
            met.add(start)
            parts.append(piece(start))
            start = links[start]
        return b"".join(parts)

    folder = follow(first, chain, sector)
    entries = {}
    for offset in range(0, len(folder), 128):
        length = struct.unpack_from("<H", folder, offset + 64)[0]
        name = folder[offset:offset + max(length - 2, 0)].decode("utf-16-le")
        entries.setdefault(name, struct.unpack_from("<II", folder, offset + 116))
    start, length = entries[wanted]
    if length >= cutoff:
        return follow(start, chain, sector)[:length]
    root = follow(entries["Root Entry"][0], chain, sector)
    table_bytes = follow(short, chain, sector)
    links = struct.unpack(f"<{len(table_bytes) // 4}I", table_bytes)
    return follow(start, links, lambda number: root[number * small:(number + 1) * small])[:length]


class Strings:
    def __init__(self, parts):
        self.parts, self.part, self.at = parts, 0, 8

    def take(self, count):
        out = b""
        while count:
            if self.at >= len(self.parts[self.part]):
                self.part, self.at = self.part + 1, 0
            piece = self.parts[self.part][self.at:self.at + count]
            out, self.at, count = out + piece, self.at + len(piece), count - len(piece)
        return out

    # Characters that run on into the next record start over with a byte that says how wide they are there.
    def characters(self, count, wide):
        text = ""
        while count:
            left = len(self.parts[self.part]) - self.at
            if not left:
                self.part, self.at = self.part + 1, 0
                wide = self.take(1)[0] & 1
                continue
            width = 2 if wide else 1
            fits = min(count, left // width)
            text += self.take(fits * width).decode("utf-16-le" if wide else "latin-1")
            count -= fits
        return text

    def next(self):
        count, flags = struct.unpack("<HB", self.take(3))
        runs = struct.unpack("<H", self.take(2))[0] if flags & 8 else 0
        extra = struct.unpack("<I", self.take(4))[0] if flags & 4 else 0
        text = self.characters(count, flags & 1)
        self.take(runs * 4 + extra)
        return text


def packed(value):
    number = float(value >> 2 if value < 1 << 31 else (value >> 2) - (1 << 30)) if value & 2 \
        else struct.unpack("<d", struct.pack("<Q", (value & 0xFFFFFFFC) << 32))[0]
    return number / 100 if value & 1 else number


def legacy(data):
    book = stream(data, "Workbook")

    def records(at):
        while at + 4 <= len(book):
            kind, length = struct.unpack_from("<HH", book, at)
            yield kind, book[at + 4:at + 4 + length]
            at += 4 + length

    names, parts, reading = [], [], False
    for kind, body in records(0):
        if kind == 0x2F:
            raise ValueError("workbook with a password")
        reading = kind == 0xFC or reading and kind == 0x3C
        if reading:
            parts.append(body)
        elif kind == 0x85 and body[5] == 0:
            text = body[8:]
            names.append((struct.unpack_from("<I", body)[0], text.decode("utf-16-le" if body[7] & 1 else "latin-1")))
        elif kind == 0x0A:
            break
    strings = Strings(parts)
    shared = [strings.next() for _ in range(struct.unpack_from("<I", parts[0], 4)[0])] if parts else []
    sheets = {}
    for offset, name in names:
        cells = {}
        for kind, body in records(offset):
            if kind == 0x0A:
                break
            if kind not in (0xFD, 0x27E, 0x203, 0xBD, 0x06):
                continue
            row, column = struct.unpack_from("<HH", body)
            if kind == 0xFD:
                cells[row, column] = shared[struct.unpack_from("<I", body, 6)[0]]
            elif kind == 0x27E:
                cells[row, column] = packed(struct.unpack_from("<I", body, 6)[0])
            elif kind == 0x203:
                cells[row, column] = struct.unpack_from("<d", body, 6)[0]
            elif kind == 0xBD:
                for i in range((len(body) - 6) // 6):
                    cells[row, column + i] = packed(struct.unpack_from("<I", body, 6 + i * 6)[0])
            elif body[12:14] != b"\xff\xff":
                cells[row, column] = struct.unpack_from("<d", body, 6)[0]
        sheets[name] = table(cells)
    return sheets
