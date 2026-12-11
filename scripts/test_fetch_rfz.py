#!/usr/bin/env python3
"""Unit tests for fetch_rfz.py."""

from __future__ import annotations

import datetime as dt
import json
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

from fetch_rfz import (
    KML_NS,
    build_kml,
    build_kmz_bytes,
    extract_features,
    prune_archives,
    run_sync,
    validate_kml_bytes,
)


def _sample_cad_payload() -> dict:
    rfz_polygon_with_hole = json.dumps(
        {
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [
                            [
                                [114.10, 22.30, 0.0],
                                [114.20, 22.30, 0.0],
                                [114.20, 22.40, 0.0],
                                [114.10, 22.40, 0.0],
                            ],
                            [
                                [114.13, 22.33, 0.0],
                                [114.16, 22.33, 0.0],
                                [114.16, 22.36, 0.0],
                                [114.13, 22.36, 0.0],
                                [114.13, 22.33, 0.0],
                            ],
                        ],
                    },
                    "properties": {
                        "name": "Victoria Harbour & Helipad <North>",
                        "description": "Effective from 01/06/2022 00:00 - until further notice",
                        "description2": 'Designated by "Director-General" of Civil Aviation',
                        "effectiveDateTime": "01/06/2022 00:00 - until further notice",
                        "link": "https://esua.cad.gov.hk/web/droneMap?a=1&b=2",
                        "weight": 1000,
                    },
                }
            ],
        }
    )

    rfz_multipolygon = json.dumps(
        {
            "type": "Feature",
            "geometry": {
                "type": "MultiPolygon",
                "coordinates": [
                    [[[114.0, 22.2], [114.05, 22.2], [114.05, 22.25], [114.0, 22.2]]],
                    [[[114.2, 22.2], [114.25, 22.2], [114.25, 22.25], [114.2, 22.2]]],
                ],
            },
            "properties": {"name": "Split RFZ Zone"},
        }
    )

    az_polygon = json.dumps(
        {
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [
                            [[114.15, 22.45, 0], [114.16, 22.45, 0], [114.16, 22.46, 0], [114.15, 22.45, 0]]
                        ],
                    },
                    "properties": {
                        "name": "Temporary Authorized Zone",
                        "description": "Event window 09:00-17:00",
                    },
                }
            ],
        }
    )

    return {
        "zipName": "20261211_03.zip",
        "rfzFeatures": [rfz_polygon_with_hole, rfz_multipolygon],
        "azFeatures": [az_polygon],
    }


class TestFetchRfz(unittest.TestCase):
    def test_kml_folders_geometries_and_xml_validity(self) -> None:
        payload = _sample_cad_payload()
        rfz = extract_features(payload["rfzFeatures"], "RFZ")
        az = extract_features(payload["azFeatures"], "AZ")
        self.assertEqual(len(rfz), 2)
        self.assertEqual(len(az), 1)

        target_date = dt.date(2026, 12, 11)
        kml_str = build_kml(rfz, az, target_date, cad_zip_name="20261211_03.zip")
        kml_bytes = kml_str.encode("utf-8")

        counts = validate_kml_bytes(kml_bytes)
        self.assertEqual(counts, {"total": 3, "rfz": 2, "az": 1})
        self.assertNotIn("th:attr", kml_str)

        ns = {"k": KML_NS}
        root = ET.fromstring(kml_bytes)
        # Verify XML-escaped characters round-trip properly
        rfz_folder = root.find(".//k:Folder[@id='RFZ_FOLDER']", ns)
        self.assertIsNotNone(rfz_folder)
        names = [el.text for el in rfz_folder.findall("k:Placemark/k:name", ns)]
        self.assertEqual(names, ["Victoria Harbour & Helipad <North>", "Split RFZ Zone"])

        # Verify outer ring closure + innerBoundaryIs hole
        first_pm = rfz_folder.findall("k:Placemark", ns)[0]
        outer_coords = first_pm.find(".//k:outerBoundaryIs/k:LinearRing/k:coordinates", ns).text.split()
        self.assertEqual(outer_coords[0], outer_coords[-1])
        self.assertIsNotNone(first_pm.find(".//k:innerBoundaryIs/k:LinearRing/k:coordinates", ns))

        # Verify MultiPolygon rendered as MultiGeometry with 2 Polygons
        second_pm = rfz_folder.findall("k:Placemark", ns)[1]
        self.assertEqual(len(second_pm.findall(".//k:MultiGeometry/k:Polygon", ns)), 2)

        # Verify AZ folder styleUrl
        az_folder = root.find(".//k:Folder[@id='AZ_FOLDER']", ns)
        self.assertEqual(az_folder.find("k:Placemark/k:styleUrl", ns).text, "#AZ_STYLE")

    def test_kmz_round_trip(self) -> None:
        payload = _sample_cad_payload()
        rfz = extract_features(payload["rfzFeatures"], "RFZ")
        az = extract_features(payload["azFeatures"], "AZ")
        target_date = dt.date(2026, 12, 11)
        kml_bytes = build_kml(rfz, az, target_date).encode("utf-8")
        kmz_bytes = build_kmz_bytes(kml_bytes, target_date)

        with tempfile.TemporaryDirectory() as tmp:
            kmz_path = Path(tmp) / "test.kmz"
            kmz_path.write_bytes(kmz_bytes)
            with zipfile.ZipFile(kmz_path, "r") as zf:
                self.assertEqual(zf.namelist(), ["doc.kml"])
                extracted = zf.read("doc.kml")
                self.assertEqual(extracted, kml_bytes)

    def test_prune_archives_respects_30_day_retention(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            arch = Path(tmp)
            today = dt.date(2026, 12, 11)
            keep_exact = arch / "2026-11-11_HK_RFZ.kml"  # 30 days old -> keep
            delete_old = arch / "2026-11-10_HK_RFZ.kml"  # 31 days old -> delete
            keep_today = arch / "2026-12-11_HK_RFZ.kml"
            unrelated = arch / "README.txt"
            for p in (keep_exact, delete_old, keep_today, unrelated):
                p.write_text("x", encoding="utf-8")

            deleted = prune_archives(arch, today, retention_days=30)
            self.assertEqual(deleted, ["2026-11-10_HK_RFZ.kml"])
            self.assertTrue(keep_exact.exists())
            self.assertTrue(keep_today.exists())
            self.assertTrue(unrelated.exists())
            self.assertFalse(delete_old.exists())

    def test_run_sync_writes_all_outputs_and_rejects_empty(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp)
            # Refuses empty payload
            with self.assertRaises(RuntimeError):
                run_sync(out_dir, target_date=dt.date(2026, 12, 11), cad_data={"rfzFeatures": [], "azFeatures": []})

            status = run_sync(
                out_dir,
                target_date=dt.date(2026, 12, 11),
                prune_days=30,
                cad_data=_sample_cad_payload(),
            )
            self.assertEqual(status["rfz_count"], 2)
            self.assertEqual(status["az_count"], 1)
            self.assertTrue((out_dir / "latest" / "HK_RFZ_Latest.kml").exists())
            self.assertTrue((out_dir / "latest" / "HK_RFZ_Latest.kmz").exists())
            self.assertTrue((out_dir / "latest" / "status.json").exists())
            self.assertTrue((out_dir / "archive" / "2026-12-11_HK_RFZ.kml").exists())


if __name__ == "__main__":
    unittest.main()
