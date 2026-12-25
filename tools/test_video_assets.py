#!/usr/bin/env python3
"""The video's SVG catalog: every file parses, ids are unique, pivots are inside, and the files match their generator."""
import pathlib, shutil, subprocess, sys, tempfile, unittest
import xml.etree.ElementTree as ET

VIDEO = pathlib.Path(__file__).resolve().parent.parent / "docs" / "video"
FILES = sorted((VIDEO / "assets").glob("*/*.svg"))


class VideoAssets(unittest.TestCase):
    def test_every_asset_parses_and_its_pivots_are_inside(self):
        self.assertGreater(len(FILES), 50)
        for path in FILES:
            with self.subTest(path.name):
                root = ET.parse(path).getroot()
                _, _, w, h = map(float, root.get("viewBox").split())
                for part in root.iter():
                    if part.get("data-pivot"):
                        x, y = map(float, part.get("data-pivot").split(","))
                        self.assertTrue(0 <= x <= w and 0 <= y <= h, part.get("id"))

    def test_ids_are_unique_across_the_catalog(self):
        ids = [e.get("id") for e in ET.parse(VIDEO / "catalog.svg").getroot().iter() if e.get("id")]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertFalse([i for i in ids if "@" in i])

    def test_committed_files_match_the_generator(self):
        with tempfile.TemporaryDirectory() as tmp:
            for name in ("build_assets.py", "repo_qr.json"):
                shutil.copy(VIDEO / name, tmp)
            subprocess.run([sys.executable, "build_assets.py"], cwd=tmp, check=True, stdout=subprocess.DEVNULL)
            for path in [*FILES, VIDEO / "catalog.svg", VIDEO / "README.md"]:
                rel = path.relative_to(VIDEO)
                self.assertEqual((pathlib.Path(tmp) / rel).read_text(), path.read_text(), str(rel))


if __name__ == "__main__":
    unittest.main()
