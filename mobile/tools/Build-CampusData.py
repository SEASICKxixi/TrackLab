"""Rebuild the offline WGS-84 campus vectors from two local OSM XML extracts.

Python 3.9+, standard library only. See assets/maps/NOTICE.txt for source URLs.
Example: python mobile/tools/Build-CampusData.py .build/map-data
"""
import argparse
from collections import Counter
import json
from pathlib import Path
from xml.etree import ElementTree as ET


CAMPUSES = {
    "changan": ("西北工业大学长安校区", "273391732"),
    "youyi": ("西北工业大学友谊校区", "177231509"),
}
# Back to front. Only roads, paths and track centre lines are open geometries.
LAYERS = ("area", "green", "water", "sport", "building", "road", "path", "track", "boundary")
LINE_LAYERS = {"road", "path", "track"}
LICENSE = "https://opendatacommons.org/licenses/odbl/1-0/"
SOURCE = "https://www.openstreetmap.org/copyright"


def classify(tags, is_campus):
    if is_campus:
        return "boundary"
    leisure = tags.get("leisure")
    if leisure == "track":
        return "track"
    road = tags.get("highway")
    if road and road not in {"construction", "proposed", "abandoned", "platform"}:
        if tags.get("area") == "yes":
            return "area"
        return "path" if road in {"path", "footway", "steps", "cycleway", "pedestrian", "bridleway"} else "road"
    if tags.get("building") not in (None, "no"):
        return "building"
    if leisure in {"pitch", "stadium", "sports_centre", "swimming_pool", "playground"}:
        return "sport"
    if tags.get("natural") == "water" or tags.get("landuse") in {"reservoir", "basin"}:
        return "water"
    if (tags.get("natural") in {"wood", "grassland", "scrub"} or
            tags.get("landuse") in {"grass", "forest", "meadow", "recreation_ground"} or
            leisure in {"garden", "park"}):
        return "green"
    if tags.get("amenity") in {"parking", "school", "university"}:
        return "area"
    return None


def clip_line(points, bounds):
    """Clip each segment. Never connect disjoint pieces across a viewport edge."""
    west, south, east, north = bounds
    part = []
    for (x, y), (u, v) in zip(points, points[1:]):
        dx, dy = u - x, v - y
        lo, hi = 0., 1.
        for p, q in ((-dx, x - west), (dx, east - x), (-dy, y - south), (dy, north - y)):
            if p < 0:
                lo = max(lo, q / p)
            elif p > 0:
                hi = min(hi, q / p)
            elif q < 0:
                lo = 1.
                break
        if lo >= hi:
            continue
        a, b = [(round(x + f * dx, 7), round(y + f * dy, 7)) for f in (lo, hi)]
        if a == b:
            continue
        if part and part[-1] != a:
            yield part
            part = []
        if not part:
            part.append(a)
        part.append(b)
    if part:
        yield part


def compile_map(file, name, campus_id):
    root = ET.parse(file).getroot()
    if root.tag != "osm":
        raise ValueError("Expected OSM XML")
    bounds = [float(root.find("bounds").attrib[k]) for k in ("minlon", "minlat", "maxlon", "maxlat")]
    w, s, e, n = bounds
    nodes = {elem.get("id"): (float(elem.get("lon")), float(elem.get("lat"))) for elem in root.findall("node")}
    layers = {layer: [] for layer in LAYERS}
    for way in root.findall("way"):
        tags = {t.get("k"): t.get("v") for t in way.findall("tag")}
        way_id = way.get("id")
        kind = classify(tags, way_id == campus_id)
        if not kind:
            continue
        points = [nodes[nd.get("ref")] for nd in way.findall("nd")]
        if kind in LINE_LAYERS:
            shapes = clip_line(points, bounds)
        else:
            # Do not invent bounding box edges for partial polygons or for
            # unassembled relation members. Omit those outer features instead.
            if len(points) < 4 or points[0] != points[-1] or not all(w <= x <= e and s <= y <= n for x, y in points):
                continue
            shapes = (points,)
        for shape in shapes:
            layers[kind].append({"kind": kind, "name": tags.get("name:zh") or tags.get("name", ""),
                                 "way": int(way_id), "points": shape})
    if len(layers["boundary"]) != 1:
        raise ValueError("Missing or incomplete campus boundary")
    xx, yy = zip(*layers["boundary"][0]["points"])
    features = [it for layer in layers.values() for it in layer]
    if not (layers["building"] and layers["road"] and layers["sport"]):
        raise ValueError("Incomplete OSM extract")
    print(file.name, dict(Counter(f["kind"] for f in features)))
    return dict(name=name, lat=round((min(yy) + max(yy))/2, 7), lon=round((min(xx) + max(xx))/2, 7),
                bounds=bounds, attribution="© OpenStreetMap contributors", source=SOURCE, license=LICENSE,
                features=features)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("extracts", type=Path, help="Directory containing changan.osm and youyi.osm")
    cli.add_argument("--out", type=Path, default=Path(__file__).resolve().parents[1]/"assets"/"maps")
    args = cli.parse_args()
    output = {key: compile_map(args.extracts / (key + ".osm"), *params) for key, params in CAMPUSES.items()}
    args.out.mkdir(parents=True, exist_ok=True)
    for code, data in output.items():
        (args.out / (code + ".json")).write_bytes(json.dumps(data, ensure_ascii=False, separators=(",", ":"),
                                                           allow_nan=False).encode("utf-8"))
