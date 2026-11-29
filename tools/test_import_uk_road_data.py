import gzip
import importlib.util
import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("import_uk_road_data.py")
SPEC = importlib.util.spec_from_file_location("road_importer", SCRIPT)
IMPORTER = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = IMPORTER
SPEC.loader.exec_module(IMPORTER)


class RoadDataImporterTest(unittest.TestCase):
    def test_exports_explicit_vehicle_limits_and_linked_calming_features(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            pbf = root / "mini.osm"
            pbf.write_text("""<?xml version=\"1.0\" encoding=\"UTF-8\"?>
<osm version=\"0.6\" generator=\"fixture\">
 <node id=\"1\" lat=\"52.0000000\" lon=\"-1.0000000\" version=\"1\"/>
 <node id=\"2\" lat=\"52.0000000\" lon=\"-0.9990000\" version=\"1\"><tag k=\"traffic_calming\" v=\"bump\"/></node>
 <node id=\"3\" lat=\"52.0000000\" lon=\"-0.9980000\" version=\"1\"/>
 <node id=\"4\" lat=\"52.0010000\" lon=\"-1.0000000\" version=\"1\"/>
 <node id=\"5\" lat=\"52.0020000\" lon=\"-1.0000000\" version=\"1\"/>
 <way id=\"101\" version=\"1\"><nd ref=\"1\"/><nd ref=\"2\"/><nd ref=\"3\"/>
  <tag k=\"highway\" v=\"residential\"/><tag k=\"maxspeed\" v=\"30\"/></way>
 <way id=\"102\" version=\"1\"><nd ref=\"4\"/><nd ref=\"5\"/>
  <tag k=\"highway\" v=\"service\"/><tag k=\"maxspeed:forward\" v=\"20\"/><tag k=\"maxspeed:backward\" v=\"10\"/></way>
 <way id=\"103\" version=\"1\"><nd ref=\"1\"/><nd ref=\"4\"/><tag k=\"highway\" v=\"footway\"/><tag k=\"maxspeed\" v=\"10\"/></way>
</osm>\n""", encoding="utf-8")
            coverage = root / "coverage.json"
            coverage.write_text(json.dumps({
                "type": "Polygon",
                "coordinates": [[[-2, 51], [0, 51], [0, 53], [-2, 53], [-2, 51]]],
            }))
            output = root / "pack"
            IMPORTER.build(pbf, coverage, "https://example.test/fixture.osm.pbf", output, "2026-01-01T00:00:00Z")
            manifest = json.loads((output / "manifest.json").read_text())
            self.assertEqual("ODbL-1.0", manifest["licence"])
            self.assertEqual("2026-01-01T00:00:00Z", manifest["snapshot"])
            self.assertEqual(1, len(manifest["tiles"]))
            tile = next(iter(manifest["tiles"]))
            with gzip.open(output / f"{tile}.sqlite.gzip", "rb") as compressed:
                database = root / "tile.sqlite"
                database.write_bytes(compressed.read())
            with sqlite3.connect(database) as db:
                self.assertEqual(3, db.execute("SELECT COUNT(*) FROM segment").fetchone()[0])
                self.assertEqual({101, 102}, {row[0] for row in db.execute("SELECT id FROM way")})
                self.assertEqual((1,), db.execute("SELECT COUNT(*) FROM feature WHERE kind='bump'").fetchone())
                self.assertEqual((101,), db.execute("SELECT way_id FROM feature_way").fetchone())


if __name__ == "__main__":
    unittest.main()
