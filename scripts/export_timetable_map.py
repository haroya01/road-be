import argparse
import json
import sys
from pathlib import Path

NOTICE = [
    "Rosenzu map.json（駅・路線）の抽出・加工データベース",
    "Open Database License (ODbL) 1.0 https://opendatacommons.org/licenses/odbl/1-0/",
    "© OpenStreetMap contributors https://www.openstreetmap.org/copyright",
    "出典：国土数値情報（鉄道データ 2024年度）（国土交通省）を加工して作成",
    "https://nlftp.mlit.go.jp/ksj/gml/datalist/KsjTmplt-N02-2024.html",
    "CC BY 4.0 https://creativecommons.org/licenses/by/4.0/",
]
OPERATORS = [
    "都営", "とさでん交通", "弘南鉄道", "山形鉄道", "明知鉄道", "伊勢鉄道", "熊本市", "熊本電気鉄道",
    "豊橋鉄道", "岡山電気軌道", "福岡市地下鉄", "神戸市営", "万葉線", "名古屋市営",
    "高松琴平電気鉄道", "沖縄都市モノレール", "京都市営", "仙台市地下鉄",
    "福井鉄道", "えちぜん鉄道", "富山地方鉄道", "函館市", "札幌市営",
]


def rows(items):
    return ",\n".join(json.dumps(item, ensure_ascii=False) for item in items)


def export(path):
    railmap = json.loads(path.read_text(encoding="utf-8"))
    lines = {line["id"]: line for line in railmap["lines"] if line["operator"] in OPERATORS}
    missing = set(OPERATORS) - {line["operator"] for line in lines.values()}
    if missing:
        raise ValueError(missing)
    hops = sorted([hop["line"], hop["a"], hop["b"]] for hop in railmap["hops"] if hop["line"] in lines)
    used = {station for hop in hops for station in hop[1:]}
    stations = sorted([s["id"], s["name"]] for s in railmap["stations"] if s["id"] in used)
    if [s[0] for s in stations] != sorted(used):
        raise ValueError("station IDs")
    named = sorted(([k, line["operator"], line["name"]] for k, line in lines.items()),
                   key=lambda row: (OPERATORS.index(row[1]), row[0]))
    parts = [("notice", NOTICE), ("lines", named), ("stations", stations), ("hops", hops)]
    return "{\n" + ",\n".join(f'"{name}": [\n{rows(items)}\n]' for name, items in parts) + "\n}\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("map_json", type=Path)
    args = parser.parse_args()
    sys.stdout.buffer.write(export(args.map_json).encode("utf-8"))
