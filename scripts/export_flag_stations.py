import argparse
import json
import sys
from pathlib import Path

HEADER = """# Rosenzu map.json（駅・路線）の抽出・加工データベース
# Open Database License (ODbL) 1.0 https://opendatacommons.org/licenses/odbl/1-0/
# © OpenStreetMap contributors https://www.openstreetmap.org/copyright
# 出典：国土数値情報（鉄道データ 2024年度）（国土交通省）を加工して作成
# https://nlftp.mlit.go.jp/ksj/gml/datalist/KsjTmplt-N02-2024.html
# CC BY 4.0 https://creativecommons.org/licenses/by/4.0/
# 広島電鉄：Rosenzu の広島駅・松川町は近隣駅等の中点による推定位置
# https://www.hiroden.co.jp/topics/2025/pdf/0803-tramdia/release.pdf
# 宮島航路：Rosenzu miyajima.json（JR西日本宮島フェリー https://jr-miyajimaferry.co.jp/timetable/）
# id\tname\tgx\tgy\tlines"""


def export(path):
    stations = json.loads(path.read_text(encoding="utf-8"))["stations"]
    if len({s["id"] for s in stations}) != len(stations):
        raise ValueError("duplicate station ID")
    yield HEADER
    for s in sorted(stations, key=lambda row: row["id"]):
        fields = (s["id"], s["name"], str(s["gx"]), str(s["gy"]), ",".join(sorted(s["lines"])))
        if any(not field or set("\r\n\t").intersection(field) for field in fields):
            raise ValueError(s["id"])
        yield "\t".join(fields)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("map_json", type=Path)
    args = parser.parse_args()
    sys.stdout.buffer.write(("\n".join(export(args.map_json)) + "\n").encode("utf-8"))
