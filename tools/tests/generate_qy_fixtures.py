"""Independent QY V1 wire fixtures; Python 3.14 stdlib Zstandard, no app codec involved."""
from pathlib import Path
import struct
from compression import zstd

ROOT = Path(__file__).parent / "fixtures" / "qy"


def text(value):
    raw = value.encode("utf-8")
    return struct.pack("<Q", len(raw)) + raw


def option(value, encode=text):
    return b"\0" if value is None else b"\1" + encode(value)


def wire(title, fen, nodes, tags, result=0, date=0, kind=None, ecco=None, position=0):
    data = struct.pack("<H", 1) + text(title) + option(fen) + struct.pack("<Q", len(nodes))
    for start, end, parent, children, comment in nodes:
        data += struct.pack("<BBIQ", start, end, parent, len(children))
        data += b"".join(struct.pack("<I", child) for child in children) + option(comment)
    data += b"".join(option(tag) for tag in tags[:4]) + bytes([result])
    data += b"".join(option(tag) for tag in tags[4:8]) + struct.pack("<Q", date)
    data += b"".join(option(tag) for tag in tags[8:])
    data += option(kind, lambda x: struct.pack("<B", x))
    return data + option(ecco, lambda x: struct.pack("<H", x)) + bytes([position])


def main():
    ROOT.mkdir(parents=True, exist_ok=True)
    samples = {
        "empty": wire("", None, [(0, 0, 0xFFFFFFFF, [], None)], [None] * 15),
        "branches": wire("清弈互操作 ♟", None, [
            (0, 0, 0xFFFFFFFF, [4, 2], " <p>根注释😀</p>\n"),
            (7, 24, 4, [3], None),
            (64, 67, 0, [], "\n#1,1#保留原文\n"),
            (88, 69, 1, [], "主线"),
            (70, 67, 0, [1, 6], ""),
            (82, 65, 6, [], "嵌套分支"),
            (1, 20, 4, [5], "<b>变招</b>"),
        ], ["红方", "", None, "黑队", "1:23", None, "赛事", "地点", "轮次", "台次",
            "裁判", "用时规则", "记录者", "作者", "A10"],
            result=254, date=0xFFFFFFFFFFFFFFFF, kind=255, ecco=65535, position=1),
        "black_start": wire("黑先", "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR b",
            [(0, 0, 0xFFFFFFFF, [1], ""), (7, 24, 0, [], None)], [None] * 15, result=2),
    }
    for name, data in samples.items():
        compressed = zstd.compress(data, level=3)
        assert compressed[:4] == bytes.fromhex("28b52ffd")
        assert zstd.decompress(compressed) == data
        (ROOT / (name + ".raw")).write_bytes(data)
        (ROOT / (name + ".qy")).write_bytes(compressed)
        print(name, "raw", len(data), "zstd", len(compressed))


if __name__ == "__main__":
    main()
