import gzip
import hashlib
import html
import json
import os
import re
import shutil
import sqlite3
import sys
import time
import urllib.parse
import urllib.request
from contextlib import closing
from datetime import date, datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit

import columns
import convert

HERE = Path(__file__).resolve().parent
OPEN_LICENSES = {
    "https://creativecommons.org/licenses/by/4.0/",
    "https://creativecommons.org/licenses/by/2.1/jp/",
    "https://creativecommons.org/publicdomain/zero/1.0/",
}
REQUIRED = {"key", "operator", "url", "credit", "title", "license", "page", "terms"}
OPTIONAL = {"homepage", "until", "withdrawn", "files", "from", "holidays", "stated", "stations", "form", "beyond",
            "permitted"}
DOWNLOAD_LIMIT = 16 * 1024 * 1024
DOWNLOAD_SECONDS = 25
RETRY_SECONDS = 3
SMALLEST_SHARE = 0.5
STAMP = "%Y%m%dT%H%M%SZ"


def load_feeds(path, railmap):
    feeds = json.loads(path.read_text(encoding="utf-8"))
    operators = {owner for _, owner, _ in railmap["lines"]}
    for feed in feeds:
        url = urlsplit(feed["url"])
        if not REQUIRED <= feed.keys() <= REQUIRED | OPTIONAL or not re.fullmatch("[a-z0-9]+", feed["key"]):
            raise ValueError(f"invalid feed {feed}")
        # A publisher that states no licence may still have answered in writing: who, when and on what terms. Such a
        # feed points at the publisher's own page where a licence would stand.
        if "permitted" in feed:
            granted = feed["permitted"]
            if not isinstance(granted, dict) or granted.keys() != {"by", "on", "terms"} \
                    or not all(isinstance(value, str) and value.strip() for value in granted.values()) \
                    or date.fromisoformat(granted["on"]).isoformat() != granted["on"] \
                    or feed["license"] != feed["terms"] or "stated" in feed:
                raise ValueError(f"permitted {feed['key']}")
        elif feed["license"] not in OPEN_LICENSES:
            raise ValueError(f"license {feed['key']}")
        # The other ODPT hosts serve data that may not be passed on.
        if url.scheme != "https" or (url.hostname.endswith("odpt.org") and url.hostname != "api-public.odpt.org"):
            raise ValueError(f"source {feed['key']}")
        for name in {"page", "terms", "homepage"} & feed.keys():
            link = urlsplit(feed[name])
            if link.scheme not in ("http", "https") or not link.hostname:
                raise ValueError(f"{name} {feed['key']}")
        if not feed["credit"].strip() or not feed["title"].strip():
            raise ValueError(f"credit {feed['key']}")
        if feed["operator"] not in operators:
            raise ValueError(f"operator {feed['key']}")
        if not set(feed.get("stations", {}).values()) <= convert.Network(railmap, feed["operator"]).near.keys():
            raise ValueError(f"stations {feed['key']}")
        if "files" in feed:
            if not {"from", "until"} <= feed.keys() or feed["url"] != feed["files"][0]["url"]:
                raise ValueError(f"files {feed['key']}")
            for file in feed["files"]:
                link = urlsplit(file["url"])
                if file.keys() - {"service", "post", "fixes", "running", "withdrawn"} != {"title", "url"} or not file["title"].strip() \
                        or file.get("service", "平日") not in columns.WEEKS \
                        or not set(file.get("running", {}).values()) <= {None, *columns.WEEKS} \
                        or (link.scheme, link.hostname) != ("https", url.hostname):
                    raise ValueError(f"files {feed['key']}")
        if feed.get("form", "boards") not in ("boards", "rows", "marks", "linkdata", "pages") \
                or ("form" in feed and "files" not in feed) \
                or (feed.get("form") in ("rows", "marks") and any("service" not in file for file in feed["files"])) \
                or ("beyond" in feed and feed.get("form") not in ("rows", "linkdata")) \
                or (feed.get("form") != "linkdata" and any({"fixes", "running"} & file.keys() for file in feed.get("files", ()))) \
                or (feed.get("form") != "boards" and any("withdrawn" in file for file in feed.get("files", ()))):
            raise ValueError(f"form {feed['key']}")
        for text in [feed.get("until"), feed.get("from")] + [
                row[end] for part in (feed, *feed.get("files", ())) for name in ("withdrawn", "holidays")
                for row in part.get(name, []) for end in ("from", "to")]:
            if text is not None and date.fromisoformat(text).isoformat() != text:
                raise ValueError(f"date {feed['key']}")
    for name in ("key", "operator"):
        if len({feed[name] for feed in feeds}) != len(feeds):
            raise ValueError(f"duplicate {name}")
    return feeds


class SecureRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, url):
        if urlsplit(url).scheme != "https":
            raise ValueError("insecure redirect")
        return super().redirect_request(request, response, code, message, headers, url)


# Some publishers hand a file out only in answer to the form on its page.
def download(url, target, post=None):
    deadline = time.monotonic() + DOWNLOAD_SECONDS
    form = urllib.parse.urlencode(post).encode() if post else None
    try:
        receive(url, target, deadline, form)
    except OSError:
        time.sleep(RETRY_SECONDS)
        receive(url, target, deadline, form)


# Every publisher's page or catalogue entry links the licence it grants, or names it in words.
def confirm(page, target, licence):
    download(page, target)
    text = html.unescape(target.read_text(encoding="utf-8", errors="replace")).replace("\\/", "/")
    if licence.split("//", 1)[-1].rstrip("/") not in text:
        raise ValueError(f"licence not stated at {page}")


def receive(url, target, deadline, form=None):
    size = 0
    with urllib.request.build_opener(SecureRedirects).open(url, form, timeout=10) as response, target.open("wb") as out:
        while True:
            chunk = response.read1(65536)
            if not chunk:
                break
            size += len(chunk)
            if size > DOWNLOAD_LIMIT or time.monotonic() > deadline:
                raise ValueError("download limit")
            out.write(chunk)
    if response.length:
        raise ValueError("download cut short")


def replace(path, write):
    part = path.with_name(path.name + ".part")
    with part.open("wb") as out:
        write(out)
        out.flush()
        os.fsync(out.fileno())
    os.replace(part, path)


class Builder:
    def __init__(self, state, railmap, feeds, fetch=download, confirm=confirm,
                 now=lambda: datetime.now(timezone.utc)):
        self.state = state
        self.railmap = railmap
        self.feeds = feeds
        self.fetch = fetch
        self.confirm = confirm
        self.now = now
        self.raw = state / "raw"
        self.work = state / "work"
        self.manifest = state / "current.json"

    def run(self):
        shutil.rmtree(self.work, ignore_errors=True)
        self.work.mkdir()
        self.raw.mkdir(exist_ok=True)
        try:
            self.build()
        finally:
            shutil.rmtree(self.work, ignore_errors=True)

    def build(self):
        current = json.loads(self.manifest.read_text(encoding="utf-8")) if self.manifest.exists() else None
        before = self.counts(current)
        chosen = []
        for config in self.feeds:
            feed = self.prepare(config, before.get(config["operator"], 0))
            if feed:
                chosen.append(feed)
            elif current is None or config["operator"] in before:
                raise ValueError(f"no usable feed for {config['key']}")
        merged = self.work / "timetable.sqlite"
        convert.merge([self.part(feed.config) for feed in chosen], merged)
        self.verify(merged, chosen, before)
        self.publish(merged, chosen, current)

    def counts(self, current):
        if current is None:
            return {}
        path = self.work / "before.sqlite"
        with gzip.open(self.packed(current["version"])) as packed, path.open("wb") as out:
            shutil.copyfileobj(packed, out)
        published = {source["operator"] for source in current["sources"]}
        with closing(sqlite3.connect(path)) as db:
            return {config["operator"]: convert.usual(db, convert.Network(self.railmap, config["operator"]).lines)
                    for config in self.feeds if config["operator"] in published}

    def prepare(self, config, before):
        key = config["key"]
        kept = sorted(self.raw.glob(f"{key}-*.zip"))
        arrived = self.work / f"{key}.zip"
        try:
            if "permitted" not in config:
                self.confirm(config["terms"], self.work / "terms", config.get("stated", config["license"]))
            self.collect(config, arrived)
            feed = self.accept(arrived, config, before)
        except Exception as error:
            print(f"timetables {key} rejected {type(error).__name__} {str(error)[:200]!r}", file=sys.stderr)
        else:
            feed.path = self.raw / f"{key}-{self.now().strftime(STAMP)}.zip"
            replace(feed.path, lambda out: out.write(arrived.read_bytes()))
            for path in kept:
                if path != feed.path:
                    path.unlink()
            print(f"timetables {key} fetched")
            return feed
        for path in reversed(kept):
            try:
                feed = self.accept(path, config, before)
            except Exception as error:
                print(f"timetables {key} unusable {type(error).__name__} {str(error)[:200]!r}", file=sys.stderr)
            else:
                print(f"timetables {key} kept {path.stem}")
                return feed
        return None

    def collect(self, config, target):
        if "files" not in config:
            self.fetch(config["url"], target)
            return
        books = [self.work / f"{config['key']}-{number}" for number in range(len(config["files"]))]
        for file, book in zip(config["files"], books):
            self.fetch(file["url"], book, *([file["post"]] if "post" in file else []))
        columns.pack(books, config, target)

    def accept(self, path, config, before):
        feed = convert.Feed(path, config, self.railmap)
        part = self.part(config)
        part.unlink(missing_ok=True)
        convert.convert(feed, part)
        with closing(sqlite3.connect(part)) as db:
            convert.compare(feed, db)
            enough(feed, db, before)
        return feed

    def verify(self, merged, feeds, before):
        with closing(sqlite3.connect(merged)) as db:
            if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
                raise ValueError("integrity_check")
            owners = {line: owner for line, owner, _ in self.railmap["lines"]}
            lines = db.execute("SELECT DISTINCT code FROM departures JOIN codes ON id=line").fetchall()
            sources = {operator for operator, in db.execute("SELECT operator FROM sources")}
            if {owners[line] for line, in lines} != sources:
                raise ValueError("departures without a source")
            for feed in feeds:
                convert.compare(feed, db)
                enough(feed, db, before.get(feed.operator, 0))

    def publish(self, merged, feeds, current):
        content = merged.read_bytes()
        digest = hashlib.sha256(content).hexdigest()
        version = digest[:16]
        packed = self.packed(version)
        if not packed.exists():
            replace(packed, lambda out: out.write(gzip.compress(content, 9, mtime=0)))
        reach = self.reach(version)
        if not reach.exists():
            replace(reach, lambda out: out.write(gzip.compress(self.graph(merged), 9, mtime=0)))
        body = json.dumps({
            "schema": 1, "version": version, "sha256": digest, "bytes": len(content),
            "sources": [{
                "operator": feed.operator, "credit": feed.config["credit"], "license": feed.config["license"],
                "start": feed.start, "end": feed.end, "fetchedAt": fetched_at(feed.path),
                "title": feed.config["title"], "page": feed.config["page"], "homepage": feed.config.get("homepage"),
                **({"files": [{"title": file["title"], "url": file["url"]} for file in feed.config["files"]]}
                   if "files" in feed.config else {}),
            } for feed in feeds],
        }, ensure_ascii=False, separators=(",", ":"))
        replace(self.manifest, lambda out: out.write(body.encode("utf-8")))
        # A client that has just read the previous manifest still asks for that file.
        if current and current["version"] != version:
            keep = {packed, reach, self.packed(current["version"]), self.reach(current["version"])}
            for pattern in ("*.sqlite.gz", "*.reach.gz"):
                for path in self.state.glob(pattern):
                    if path not in keep:
                        path.unlink()
        print(f"timetables version={version} bytes={len(content)} gzip={packed.stat().st_size} operators={len(feeds)}")

    def part(self, config):
        return self.work / f"{config['key']}.sqlite"

    def packed(self, version):
        return self.state / f"{version}.sqlite.gz"

    def reach(self, version):
        return self.state / f"{version}.reach.gz"

    def graph(self, merged):
        owners = {line: owner for line, owner, _ in self.railmap["lines"]}
        with closing(sqlite3.connect(merged)) as db:
            rows = convert.reach_lines(db, owners)
            return "".join("\t".join(map(str, row)) + "\n" for row in rows).encode("utf-8")


def enough(feed, db, before):
    count = convert.usual(db, feed.network.lines)
    if count < before * SMALLEST_SHARE:
        raise ValueError(f"{feed.operator} departures {before} -> {count}")


def fetched_at(path):
    return datetime.strptime(path.stem.rsplit("-", 1)[1], STAMP).strftime("%Y-%m-%dT%H:%M:%SZ")


def main():
    railmap = json.loads((HERE / "map.json").read_text(encoding="utf-8"))
    Builder(Path(sys.argv[1]), railmap, load_feeds(HERE / "feeds.json", railmap)).run()


if __name__ == "__main__":
    main()
