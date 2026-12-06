"""Generate the bundled icon catalog from Tabler Icons and Lucide.

Both projects publish flattened path nodes, so no SVG parsing is required. Usage:

    python tools/icons/generate_icons.py

Outputs:
    androidApp/src/main/assets/icons/index.json
    androidApp/src/main/assets/icons/paths/<set>/<shard>.json
    androidApp/src/main/assets/icons/licenses/*.txt
"""

from __future__ import annotations

import io
import json
import os
import shutil
import tarfile
import urllib.request
from pathlib import Path

TABLER_VERSION = "3.55.0"
LUCIDE_VERSION = "1.88.0"
TABLER_URL = f"https://registry.npmjs.org/@tabler/icons/-/icons-{TABLER_VERSION}.tgz"
LUCIDE_URL = f"https://registry.npmjs.org/lucide-static/-/lucide-static-{LUCIDE_VERSION}.tgz"

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "androidApp/src/main/assets/icons"
CACHE = Path(os.environ.get("ICON_CACHE", Path.home() / ".cache" / "flowglass-icons"))

TABLER_CATEGORY = {
    "Arrows": "箭头", "Text": "文本", "Design": "设计", "Media": "媒体",
    "Communication": "沟通", "Devices": "设备", "System": "系统", "Users": "用户",
    "Files": "文件", "Map": "位置", "Weather": "天气", "Shopping": "购物",
    "Brand": "品牌", "Development": "开发", "Health": "健康", "Security": "安全",
    "Time": "时间", "Numbers": "数字", "Letters": "字母", "Math": "数学",
    "Shapes": "形状", "Charts": "图表", "Buildings": "建筑", "Vehicles": "交通",
    "Sports": "运动", "Food": "食物", "Nature": "自然", "Music": "音乐",
    "Photography": "摄影", "Gaming": "游戏", "E-commerce": "电商", "Logic": "逻辑",
    "Git": "版本", "Mood": "表情", "Currencies": "货币", "Laundry": "生活",
    "Home": "家居", "Document": "文档", "Electrical": "电气", "Extensions": "扩展",
    "Layout": "布局", "Tools": "工具", "Others": "其他",
}

# Lucide has no categories; these keyword groups are enough for the picker filter.
LUCIDE_RULES = [
    ("箭头", ("arrow", "chevron", "corner", "move", "redo", "undo", "refresh", "rotate")),
    ("媒体", ("play", "pause", "music", "video", "camera", "image", "mic", "volume", "headphone", "film", "radio", "speaker")),
    ("文件", ("file", "folder", "save", "download", "upload", "archive", "clipboard", "copy", "trash", "inbox")),
    ("沟通", ("mail", "message", "send", "phone", "call", "chat", "reply", "forward", "at-sign", "rss")),
    ("设备", ("phone", "laptop", "monitor", "printer", "battery", "cpu", "server", "hard-drive", "usb", "plug", "keyboard", "mouse")),
    ("网络", ("wifi", "bluetooth", "globe", "link", "network", "signal", "cloud", "database", "router")),
    ("时间", ("clock", "calendar", "timer", "alarm", "hourglass", "watch")),
    ("天气", ("sun", "moon", "cloud", "rain", "snow", "wind", "thermometer", "umbrella", "sunrise", "sunset")),
    ("用户", ("user", "people", "contact", "person", "users", "baby", "smile")),
    ("安全", ("lock", "unlock", "key", "shield", "fingerprint", "scan", "eye")),
    ("编辑", ("edit", "pencil", "brush", "palette", "scissors", "crop", "wand", "type", "bold", "italic")),
    ("图表", ("chart", "trend", "activity", "gauge", "target", "crosshair", "pie", "bar-")),
    ("交通", ("car", "bus", "truck", "bike", "train", "plane", "rocket", "ship", "anchor", "map", "navigation", "compass")),
    ("购物", ("shopping", "cart", "wallet", "credit-card", "banknote", "coin", "gift", "tag", "ticket", "receipt", "percent")),
    ("自然", ("leaf", "flower", "tree", "mountain", "flame", "droplet", "bug", "paw", "feather")),
    ("开发", ("code", "terminal", "git", "braces", "brackets", "binary", "bug", "regex", "variable")),
]

ZH = json.loads((Path(__file__).with_name("zh.json")).read_text(encoding="utf-8"))


def download(url: str, target: Path) -> Path:
    if target.exists():
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(url) as response, open(target, "wb") as out:
        shutil.copyfileobj(response, out)
    return target


def extract(tgz: Path, target: Path) -> Path:
    if target.exists():
        return target
    target.mkdir(parents=True, exist_ok=True)
    with tarfile.open(tgz, "r:gz") as tar:
        tar.extractall(target)
    return target


def num(value, default=0.0) -> float:
    try:
        return float(str(value))
    except (TypeError, ValueError):
        return default


def fmt(value: float) -> str:
    return ("%g" % value)


def rect_path(attrs: dict) -> str:
    x, y = num(attrs.get("x")), num(attrs.get("y"))
    w, h = num(attrs.get("width")), num(attrs.get("height"))
    rx = num(attrs.get("rx"), 0.0)
    ry = num(attrs.get("ry"), rx)
    rx = min(rx, w / 2)
    ry = min(ry, h / 2)
    if rx <= 0 or ry <= 0:
        return f"M{fmt(x)} {fmt(y)}h{fmt(w)}v{fmt(h)}h{fmt(-w)}z"
    return (
        f"M{fmt(x + rx)} {fmt(y)}h{fmt(w - 2 * rx)}"
        f"a{fmt(rx)} {fmt(ry)} 0 0 1 {fmt(rx)} {fmt(ry)}v{fmt(h - 2 * ry)}"
        f"a{fmt(rx)} {fmt(ry)} 0 0 1 {fmt(-rx)} {fmt(ry)}h{fmt(-(w - 2 * rx))}"
        f"a{fmt(rx)} {fmt(ry)} 0 0 1 {fmt(-rx)} {fmt(-ry)}v{fmt(-(h - 2 * ry))}"
        f"a{fmt(rx)} {fmt(ry)} 0 0 1 {fmt(rx)} {fmt(-ry)}z"
    )


def ellipse_path(cx: float, cy: float, rx: float, ry: float) -> str:
    return (
        f"M{fmt(cx - rx)} {fmt(cy)}"
        f"a{fmt(rx)} {fmt(ry)} 0 1 0 {fmt(2 * rx)} 0"
        f"a{fmt(rx)} {fmt(ry)} 0 1 0 {fmt(-2 * rx)} 0z"
    )


def node_to_path(kind: str, attrs: dict) -> str | None:
    if kind == "path":
        return attrs.get("d")
    if kind == "circle":
        return ellipse_path(num(attrs.get("cx")), num(attrs.get("cy")), num(attrs.get("r")), num(attrs.get("r")))
    if kind == "ellipse":
        return ellipse_path(num(attrs.get("cx")), num(attrs.get("cy")), num(attrs.get("rx")), num(attrs.get("ry")))
    if kind == "rect":
        return rect_path(attrs)
    if kind == "line":
        return f"M{fmt(num(attrs.get('x1')))} {fmt(num(attrs.get('y1')))}L{fmt(num(attrs.get('x2')))} {fmt(num(attrs.get('y2')))}"
    if kind in ("polyline", "polygon"):
        points = [p for p in str(attrs.get("points", "")).replace(",", " ").split() if p]
        if len(points) < 4:
            return None
        pairs = list(zip(points[0::2], points[1::2]))
        path = "M" + "L".join(f"{p[0]} {p[1]}" for p in pairs)
        return path + ("z" if kind == "polygon" else "")
    return None


def style_of(attrs: dict, default_filled: bool) -> str:
    fill = str(attrs.get("fill", "")).strip().lower()
    stroke = str(attrs.get("stroke", "")).strip().lower()
    if stroke == "none":
        return "f:"
    if fill and fill != "none" and fill != "transparent":
        return "f:"
    return "s:" if not default_filled else "f:"


def category_for_lucide(name: str, tags: list[str]) -> str:
    haystack = name + " " + " ".join(tags)
    for category, words in LUCIDE_RULES:
        if any(word in haystack for word in words):
            return category
    return "通用"


def shard_for(name: str) -> str:
    first = name[:1].lower()
    return first if ("a" <= first <= "z" or "0" <= first <= "9") else "_"


def load_tabler(root: Path):
    meta = json.loads((root / "package/icons.json").read_text(encoding="utf-8"))
    entries = {}
    for slug, item in meta.items():
        category = TABLER_CATEGORY.get(item.get("category", ""), "其他")
        tags = [t for t in item.get("tags", []) if t][:8]
        entries[slug] = (category, tags)
    return entries


def load_nodes(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def convert(nodes: dict, id_prefix: str, set_name: str, default_filled: bool, category_lookup, style_name: str):
    paths = {}
    index = []
    for name, node_list in nodes.items():
        out = []
        has_fill = False
        for node in node_list:
            if not isinstance(node, list) or len(node) < 2 or not isinstance(node[1], dict):
                continue
            kind, attrs = node[0], node[1]
            d = node_to_path(kind, attrs)
            if not d:
                continue
            prefix = style_of(attrs, default_filled)
            if prefix == "f:":
                has_fill = True
            out.append(prefix + d)
        if not out:
            continue
        icon_id = f"{id_prefix}:{name}"
        category, tags = category_lookup(name)
        paths[icon_id] = out
        index.append({
            "id": icon_id,
            "set": set_name,
            "name": name,
            "style": style_name,
            "category": category,
            "tags": " ".join(str(t) for t in tags),
            "zh": ZH.get(name, ""),
        })
    return index, paths


def main() -> None:
    TABLER_DIR = extract(download(TABLER_URL, CACHE / f"tabler-{TABLER_VERSION}.tgz"), CACHE / f"tabler-{TABLER_VERSION}")
    LUCIDE_DIR = extract(download(LUCIDE_URL, CACHE / f"lucide-{LUCIDE_VERSION}.tgz"), CACHE / f"lucide-{LUCIDE_VERSION}")

    tabler_meta = load_tabler(TABLER_DIR)
    lucide_tags = json.loads((LUCIDE_DIR / "package/tags.json").read_text(encoding="utf-8"))

    def tabler_lookup(name: str):
        return tabler_meta.get(name, ("其他", []))

    def lucide_lookup(name: str):
        tags = lucide_tags.get(name, [])
        return category_for_lucide(name, tags), tags[:8]

    all_index = []
    all_paths = {}

    for file_name, default_filled, style_name, id_prefix in (
        ("tabler-nodes-outline.json", False, "outline", "tabler"),
        ("tabler-nodes-filled.json", True, "filled", "tabler-filled"),
    ):
        nodes = load_nodes(TABLER_DIR / "package" / file_name)
        index, paths = convert(nodes, id_prefix, "tabler", default_filled, tabler_lookup, style_name)
        all_index += index
        all_paths.update(paths)

    nodes = load_nodes(LUCIDE_DIR / "package/icon-nodes.json")
    index, paths = convert(nodes, "lucide", "lucide", False, lucide_lookup, "outline")
    all_index += index
    all_paths.update(paths)

    all_index.sort(key=lambda e: (e["set"], e["style"], e["name"]))

    if ASSETS.exists():
        shutil.rmtree(ASSETS)
    (ASSETS / "paths").mkdir(parents=True)
    (ASSETS / "licenses").mkdir(parents=True)

    (ASSETS / "index.json").write_text(
        json.dumps(all_index, ensure_ascii=False, separators=(",", ":")), encoding="utf-8"
    )

    shards: dict[tuple[str, str], dict[str, list[str]]] = {}
    for icon_id, path_list in all_paths.items():
        set_name, name = icon_id.split(":", 1)
        shards.setdefault((set_name, shard_for(name)), {})[icon_id] = path_list
    for (set_name, shard), items in shards.items():
        target = ASSETS / "paths" / set_name
        target.mkdir(exist_ok=True)
        (target / f"{shard}.json").write_text(
            json.dumps(items, ensure_ascii=False, separators=(",", ":")), encoding="utf-8"
        )

    shutil.copyfile(TABLER_DIR / "package/LICENSE", ASSETS / "licenses/tabler.txt")
    shutil.copyfile(LUCIDE_DIR / "package/LICENSE", ASSETS / "licenses/lucide.txt")

    print(f"icons: {len(all_index)}")
    print(f"tabler: {sum(1 for e in all_index if e['set'] == 'tabler')}")
    print(f"lucide: {sum(1 for e in all_index if e['set'] == 'lucide')}")
    print(f"index bytes: {(ASSETS / 'index.json').stat().st_size}")
    print(f"path bytes: {sum(p.stat().st_size for p in (ASSETS / 'paths').rglob('*.json'))}")


if __name__ == "__main__":
    main()
