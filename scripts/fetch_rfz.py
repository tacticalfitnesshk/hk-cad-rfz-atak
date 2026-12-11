#!/usr/bin/env python3
"""Fetch daily Hong Kong CAD eSUA RFZ/AZ data and generate clean KML 2.2, KMZ,
status metadata, and a rolling daily archive.

Zero third-party dependencies — runs with standard Python 3.9+ on macOS, Linux,
and GitHub Actions.
"""

from __future__ import annotations

import argparse
import datetime as dt
import gzip
import hashlib
import json
import os
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any
from xml.sax.saxutils import escape as xml_escape
import zipfile

ESUA_GET_DATA_URL = "https://esua.cad.gov.hk/web/droneMap/getData"
GITHUB_OWNER = "tacticalfitnesshk"
GITHUB_REPO = "hk-cad-rfz-atak"
RAW_BASE_URL = f"https://raw.githubusercontent.com/{GITHUB_OWNER}/{GITHUB_REPO}/main"

HKT = dt.timezone(dt.timedelta(hours=8))
ARCHIVE_FILENAME_RE = re.compile(r"^(\d{4}-\d{2}-\d{2})_HK_RFZ\.kml$")

KML_NS = "http://www.opengis.net/kml/2.2"


def today_hkt() -> dt.date:
    return dt.datetime.now(HKT).date()


def fetch_cad_data(
    target_date: dt.date,
    url: str = ESUA_GET_DATA_URL,
    timeout: int = 60,
    retries: int = 3,
) -> dict[str, Any]:
    """Call POST /web/droneMap/getData for the given HKT date with retry/backoff."""
    body = urllib.parse.urlencode({"date": target_date.isoformat()}).encode("utf-8")
    headers = {
        "User-Agent": "hk-cad-rfz-atak/1.0 (+https://github.com/tacticalfitnesshk/hk-cad-rfz-atak)",
        "Accept": "application/json",
        "Accept-Encoding": "gzip",
        "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
        "X-Requested-With": "XMLHttpRequest",
    }

    last_err: Exception | None = None
    for attempt in range(1, retries + 1):
        try:
            req = urllib.request.Request(url, data=body, headers=headers, method="POST")
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read()
                if resp.headers.get("Content-Encoding", "").lower() == "gzip":
                    raw = gzip.decompress(raw)
                payload = json.loads(raw.decode("utf-8"))
                if payload.get("resultCode") != 0:
                    raise RuntimeError(
                        f"CAD API returned non-zero resultCode={payload.get('resultCode')!r}"
                    )
                if not isinstance(payload.get("data"), dict):
                    raise RuntimeError("CAD API response missing 'data' object")
                return payload["data"]
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, RuntimeError) as exc:
            last_err = exc
            if attempt < retries:
                sleep_s = 2 * attempt
                print(
                    f"[warn] Attempt {attempt}/{retries} failed ({exc}); retrying in {sleep_s}s...",
                    file=sys.stderr,
                )
                time.sleep(sleep_s)
    raise RuntimeError(f"Failed to fetch CAD eSUA data after {retries} attempts: {last_err}")


def extract_features(raw_items: Any, zone_type: str) -> list[dict[str, Any]]:
    """Normalize CAD's rfzFeatures / azFeatures array into GeoJSON Feature dicts."""
    if not raw_items:
        return []

    features: list[dict[str, Any]] = []
    for item in raw_items:
        obj = json.loads(item) if isinstance(item, str) else item
        if not isinstance(obj, dict):
            continue
        obj_type = obj.get("type")
        if obj_type == "FeatureCollection":
            for feat in obj.get("features") or []:
                if isinstance(feat, dict) and feat.get("geometry"):
                    features.append(_normalize_feature(feat, zone_type))
        elif obj_type == "Feature" and obj.get("geometry"):
            features.append(_normalize_feature(obj, zone_type))
    return features


def _normalize_feature(feature: dict[str, Any], zone_type: str) -> dict[str, Any]:
    props = dict(feature.get("properties") or {})
    props.setdefault("type", zone_type)
    return {
        "type": "Feature",
        "geometry": feature["geometry"],
        "properties": props,
    }


def _format_coord(pt: list[float] | tuple[float, ...]) -> str:
    lon = pt[0]
    lat = pt[1]
    alt = pt[2] if len(pt) >= 3 and pt[2] is not None else 0
    # Strip trailing .0 on altitude for cleaner KML
    alt_str = "0" if alt == 0 else str(alt)
    return f"{lon},{lat},{alt_str}"


def _format_ring_coords(ring: list[list[float]]) -> str:
    if not ring:
        return ""
    pts = list(ring)
    if len(pts) >= 3 and (pts[0][0] != pts[-1][0] or pts[0][1] != pts[-1][1]):
        pts.append(pts[0])
    return " ".join(_format_coord(pt) for pt in pts)


def _polygon_to_kml(rings: list[list[list[float]]]) -> str:
    if not rings:
        return ""
    parts = [
        "<Polygon>",
        "<altitudeMode>clampToGround</altitudeMode>",
        "<outerBoundaryIs><LinearRing><coordinates>",
        _format_ring_coords(rings[0]),
        "</coordinates></LinearRing></outerBoundaryIs>",
    ]
    for hole in rings[1:]:
        if hole:
            parts.extend(
                [
                    "<innerBoundaryIs><LinearRing><coordinates>",
                    _format_ring_coords(hole),
                    "</coordinates></LinearRing></innerBoundaryIs>",
                ]
            )
    parts.append("</Polygon>")
    return "".join(parts)


def geometry_to_kml(geometry: dict[str, Any]) -> str:
    """Convert a GeoJSON geometry object to KML 2.2 geometry XML."""
    gtype = geometry.get("type")
    coords = geometry.get("coordinates")
    if not coords:
        return ""

    if gtype == "Polygon":
        return _polygon_to_kml(coords)
    if gtype == "MultiPolygon":
        polys = [_polygon_to_kml(poly) for poly in coords if poly]
        return f"<MultiGeometry>{''.join(polys)}</MultiGeometry>" if polys else ""
    if gtype == "LineString":
        line = " ".join(_format_coord(pt) for pt in coords)
        return f"<LineString><altitudeMode>clampToGround</altitudeMode><coordinates>{line}</coordinates></LineString>"
    if gtype == "MultiLineString":
        lines = [
            f"<LineString><altitudeMode>clampToGround</altitudeMode><coordinates>{' '.join(_format_coord(pt) for pt in seg)}</coordinates></LineString>"
            for seg in coords
            if seg
        ]
        return f"<MultiGeometry>{''.join(lines)}</MultiGeometry>" if lines else ""
    if gtype == "Point":
        return f"<Point><altitudeMode>clampToGround</altitudeMode><coordinates>{_format_coord(coords)}</coordinates></Point>"
    if gtype == "MultiPoint":
        pts = [
            f"<Point><altitudeMode>clampToGround</altitudeMode><coordinates>{_format_coord(pt)}</coordinates></Point>"
            for pt in coords
        ]
        return f"<MultiGeometry>{''.join(pts)}</MultiGeometry>" if pts else ""
    return ""


def _build_placemark(feature: dict[str, Any], zone_type: str, index: int, target_date: dt.date) -> str:
    geom_xml = geometry_to_kml(feature["geometry"])
    if not geom_xml:
        return ""

    props = feature.get("properties") or {}
    name = str(props.get("name") or f"{zone_type} Zone #{index}").strip()
    desc1 = str(props.get("description") or "").strip()
    desc2 = str(props.get("description2") or "").strip()
    eff_dt = str(props.get("effectiveDateTime") or props.get("displayDateTime") or "").strip()
    link = str(props.get("link") or "").strip()
    weight = str(props.get("weight") or "").strip()

    desc_lines = [line for line in [desc1, desc2] if line]
    if eff_dt and eff_dt not in desc1:
        desc_lines.append(f"Effective: {eff_dt}")
    if link:
        desc_lines.append(f"Reference: {link}")
    desc_lines.append(f"Zone Type: {zone_type} | CAD Date: {target_date.isoformat()} HKT")
    description = "\n".join(desc_lines)

    style_url = "#RFZ_STYLE" if zone_type == "RFZ" else "#AZ_STYLE"

    ext_pairs = [
        ("type", zone_type),
        ("effectiveDateTime", eff_dt),
        ("description2", desc2),
        ("link", link),
        ("weight", weight),
        ("cadDateHkt", target_date.isoformat()),
    ]
    ext_xml = "".join(
        f'<Data name="{xml_escape(k, {"\"": "&quot;"})}"><value>{xml_escape(v)}</value></Data>'
        for k, v in ext_pairs
        if v != ""
    )

    return (
        "<Placemark>"
        f"<name>{xml_escape(name)}</name>"
        f"<description>{xml_escape(description)}</description>"
        f"<styleUrl>{style_url}</styleUrl>"
        f"<ExtendedData>{ext_xml}</ExtendedData>"
        f"{geom_xml}"
        "</Placemark>"
    )


def build_kml(
    rfz_features: list[dict[str, Any]],
    az_features: list[dict[str, Any]],
    target_date: dt.date,
    cad_zip_name: str = "",
) -> str:
    """Build clean, OGC KML 2.2 valid XML with separate RFZ and AZ folders."""
    doc_name = f"Hong Kong CAD Drone RFZ ({target_date.isoformat()} HKT)"
    doc_desc = (
        f"Daily Hong Kong CAD eSUA Drone Map zones for {target_date.isoformat()} (HKT). "
        f"RFZ: {len(rfz_features)}, AZ: {len(az_features)}."
        + (f" Source package: {cad_zip_name}." if cad_zip_name else "")
    )

    rfz_placemarks = [
        pm
        for idx, feat in enumerate(rfz_features, start=1)
        if (pm := _build_placemark(feat, "RFZ", idx, target_date))
    ]
    az_placemarks = [
        pm
        for idx, feat in enumerate(az_features, start=1)
        if (pm := _build_placemark(feat, "AZ", idx, target_date))
    ]

    parts = [
        '<?xml version="1.0" encoding="UTF-8"?>\n',
        f'<kml xmlns="{KML_NS}">\n',
        "<Document>\n",
        f"  <name>{xml_escape(doc_name)}</name>\n",
        f"  <description>{xml_escape(doc_desc)}</description>\n",
        '  <Style id="RFZ_STYLE">\n',
        "    <LineStyle><color>cc0000ff</color><width>2.0</width></LineStyle>\n",
        "    <PolyStyle><color>800000ff</color><fill>1</fill><outline>1</outline></PolyStyle>\n",
        "  </Style>\n",
        '  <Style id="AZ_STYLE">\n',
        "    <LineStyle><color>cc00aaff</color><width>2.0</width></LineStyle>\n",
        "    <PolyStyle><color>7f00aaff</color><fill>1</fill><outline>1</outline></PolyStyle>\n",
        "  </Style>\n",
        '  <Folder id="RFZ_FOLDER">\n',
        "    <name>Restricted Flying Zones (RFZ)</name>\n",
        "    <open>0</open>\n",
        "\n".join(f"    {pm}" for pm in rfz_placemarks),
        "\n  </Folder>\n",
        '  <Folder id="AZ_FOLDER">\n',
        "    <name>Authorized Zones (AZ)</name>\n",
        "    <open>0</open>\n",
        "\n".join(f"    {pm}" for pm in az_placemarks),
        "\n  </Folder>\n",
        "</Document>\n",
        "</kml>\n",
    ]
    return "".join(parts)


def validate_kml_bytes(kml_bytes: bytes) -> dict[str, int]:
    """Validate KML XML well-formedness, absence of th:attr bug, and return folder counts."""
    if b"th:attr" in kml_bytes:
        raise ValueError("Invalid Thymeleaf th:attr attribute detected in KML")
    root = ET.fromstring(kml_bytes)
    ns = {"kml": KML_NS}
    folders = root.findall(".//kml:Folder", ns)
    counts: dict[str, int] = {"total": 0, "rfz": 0, "az": 0}
    for folder in folders:
        fid = folder.attrib.get("id", "")
        pms = folder.findall("kml:Placemark", ns)
        if fid == "RFZ_FOLDER":
            counts["rfz"] = len(pms)
        elif fid == "AZ_FOLDER":
            counts["az"] = len(pms)
    counts["total"] = len(root.findall(".//kml:Placemark", ns))
    return counts


def build_kmz_bytes(kml_bytes: bytes, target_date: dt.date) -> bytes:
    """Create a deterministic, compressed KMZ archive containing doc.kml."""
    import io

    buf = io.BytesIO()
    zinfo = zipfile.ZipInfo("doc.kml", date_time=(target_date.year, target_date.month, target_date.day, 6, 0, 0))
    zinfo.compress_type = zipfile.ZIP_DEFLATED
    zinfo.external_attr = 0o644 << 16
    with zipfile.ZipFile(buf, mode="w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.writestr(zinfo, kml_bytes)
    kmz_bytes = buf.getvalue()

    # Verify KMZ integrity round-trip
    with zipfile.ZipFile(io.BytesIO(kmz_bytes), mode="r") as zf:
        if zf.testzip() is not None:
            raise ValueError("KMZ CRC check failed")
        doc_bytes = zf.read("doc.kml")
        validate_kml_bytes(doc_bytes)
    return kmz_bytes


def atomic_write_bytes(dest: Path, data: bytes) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(dir=str(dest.parent), prefix=f".{dest.name}.", suffix=".tmp")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        os.replace(tmp_name, dest)
    except Exception:
        if os.path.exists(tmp_name):
            os.unlink(tmp_name)
        raise


def prune_archives(archive_dir: Path, reference_date: dt.date, retention_days: int) -> list[str]:
    """Delete archive files strictly older than retention_days based on YYYY-MM-DD filename."""
    if retention_days < 0 or not archive_dir.exists():
        return []
    deleted: list[str] = []
    for entry in sorted(archive_dir.iterdir()):
        if not entry.is_file():
            continue
        m = ARCHIVE_FILENAME_RE.match(entry.name)
        if not m:
            continue
        try:
            file_date = dt.date.fromisoformat(m.group(1))
        except ValueError:
            continue
        age_days = (reference_date - file_date).days
        if age_days > retention_days:
            entry.unlink()
            deleted.append(entry.name)
    return deleted


def run_sync(
    out_dir: Path,
    target_date: dt.date | None = None,
    prune_days: int = 30,
    allow_empty: bool = False,
    cad_data: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """End-to-end sync: fetch CAD eSUA data, generate & validate KML/KMZ/status, archive, prune."""
    date_hkt = target_date or today_hkt()
    data = cad_data if cad_data is not None else fetch_cad_data(date_hkt)

    rfz_features = extract_features(data.get("rfzFeatures"), "RFZ")
    az_features = extract_features(data.get("azFeatures"), "AZ")
    total = len(rfz_features) + len(az_features)

    if total == 0 and not allow_empty:
        raise RuntimeError(
            f"Refusing to overwrite live files: CAD API returned 0 zones for {date_hkt.isoformat()}"
        )

    cad_zip_name = str(data.get("zipName") or f"{date_hkt.strftime('%Y%m%d')}_03.zip")
    kml_text = build_kml(rfz_features, az_features, date_hkt, cad_zip_name=cad_zip_name)
    kml_bytes = kml_text.encode("utf-8")
    counts = validate_kml_bytes(kml_bytes)
    kmz_bytes = build_kmz_bytes(kml_bytes, date_hkt)

    latest_dir = out_dir / "latest"
    archive_dir = out_dir / "archive"
    latest_kml_path = latest_dir / "HK_RFZ_Latest.kml"
    latest_kmz_path = latest_dir / "HK_RFZ_Latest.kmz"
    status_path = latest_dir / "status.json"
    archive_kml_path = archive_dir / f"{date_hkt.isoformat()}_HK_RFZ.kml"

    atomic_write_bytes(latest_kml_path, kml_bytes)
    atomic_write_bytes(latest_kmz_path, kmz_bytes)
    atomic_write_bytes(archive_kml_path, kml_bytes)

    pruned = prune_archives(archive_dir, date_hkt, prune_days)

    now_utc = dt.datetime.now(dt.timezone.utc).replace(microsecond=0)
    now_hkt = now_utc.astimezone(HKT)
    status = {
        "source": "Hong Kong CAD eSUA Drone Map",
        "source_api": ESUA_GET_DATA_URL,
        "cad_date_hkt": date_hkt.isoformat(),
        "cad_zip_name": cad_zip_name,
        "updated_at_hkt": now_hkt.isoformat(),
        "updated_at_utc": now_utc.isoformat().replace("+00:00", "Z"),
        "rfz_count": counts["rfz"],
        "az_count": counts["az"],
        "total_zones": counts["total"],
        "kml_bytes": len(kml_bytes),
        "kmz_bytes": len(kmz_bytes),
        "kml_sha256": hashlib.sha256(kml_bytes).hexdigest(),
        "kmz_sha256": hashlib.sha256(kmz_bytes).hexdigest(),
        "permanent_urls": {
            "kmz": f"{RAW_BASE_URL}/latest/HK_RFZ_Latest.kmz",
            "kml": f"{RAW_BASE_URL}/latest/HK_RFZ_Latest.kml",
            "status": f"{RAW_BASE_URL}/latest/status.json",
        },
        "archive_file": f"archive/{archive_kml_path.name}",
        "pruned_archives": pruned,
    }
    atomic_write_bytes(status_path, (json.dumps(status, indent=2) + "\n").encode("utf-8"))
    return status


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Sync Hong Kong CAD eSUA RFZ/AZ zones to KML/KMZ.")
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=Path("."),
        help="Repository root directory where latest/ and archive/ live (default: .)",
    )
    parser.add_argument(
        "--date",
        type=str,
        default=None,
        help="Optional HKT date in YYYY-MM-DD format (defaults to today in Asia/Hong_Kong)",
    )
    parser.add_argument(
        "--prune-days",
        type=int,
        default=30,
        help="Delete archive KMLs strictly older than this many days (default: 30; -1 disables)",
    )
    parser.add_argument(
        "--allow-empty",
        action="store_true",
        help="Allow writing output even if 0 features are returned",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    target = dt.date.fromisoformat(args.date) if args.date else today_hkt()
    status = run_sync(
        out_dir=args.out_dir,
        target_date=target,
        prune_days=args.prune_days,
        allow_empty=args.allow_empty,
    )
    print(
        f"Synced HK CAD eSUA ({status['cad_date_hkt']} HKT): "
        f"RFZ={status['rfz_count']}, AZ={status['az_count']}, "
        f"KML={status['kml_bytes']:,}B, KMZ={status['kmz_bytes']:,}B, "
        f"Pruned={len(status['pruned_archives'])}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
