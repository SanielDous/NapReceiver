#!/usr/bin/env python3
"""Self-test of check_mapping.py on made-up packages. Run: python3 -I .github/release/test_check_mapping.py"""

import contextlib
import importlib.util
import io
import tempfile
import unittest
import zipfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("check_mapping", Path(__file__).with_name("check_mapping.py"))
check_mapping = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_mapping)

APP = "io.github.sanieldous.napreceiver"
MAPPING = f"# compiler: R8\n# pg_map_id: abc123\n{APP}.MainActivity -> {APP}.MainActivity:\n{APP}.data.CameraStore -> {APP}.data.a:\n"


def dex(map_id="abc123"):
    marker = f',"pg-map-id":"{map_id}"' if map_id else ""
    return b'dex\n039\0junk\0~~R8{"backend":"dex","min-api":33' + marker.encode() + b',"r8-mode":"full","version":"9.5.0"}\0'


class CheckMappingTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)

    def package(self, name, files):
        path = self.folder / name
        with zipfile.ZipFile(path, "w") as archive:
            for entry, data in files.items():
                archive.writestr(entry, data)
        return str(path)

    def bundle(self, mapping=MAPPING, **files):
        content = {"base/dex/classes.dex": dex(), "base/dex/classes2.dex": dex()}
        if mapping is not None:
            content[check_mapping.IN_BUNDLE] = mapping
        content.update(files)
        return self.package("app.aab", content)

    def run_main(self, *arguments):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_mapping.main(list(arguments))
        return code, out.getvalue()

    def refused(self, words, *arguments):
        code, out = self.run_main(*arguments)
        self.assertEqual(code, 1, out)
        self.assertIn("::error::", out)
        self.assertIn(words, out)

    def test_a_bundle_with_its_mapping_passes_and_hands_it_on(self):
        target = self.folder / "mapping.txt"
        code, out = self.run_main(self.bundle(), "--out", str(target))
        self.assertEqual(code, 0, out)
        self.assertIn("renames 1 of 2 classes", out)
        self.assertEqual(target.read_text(encoding="utf-8"), MAPPING)

    def test_a_bundle_without_a_mapping_is_refused(self):
        self.refused("holds no mapping file", self.bundle(mapping=None))

    def test_an_empty_mapping_is_refused(self):
        self.refused("no pg_map_id", self.bundle(mapping=""))

    def test_the_mapping_of_another_build_is_refused(self):
        self.refused("does not belong to", self.bundle(mapping=MAPPING.replace("abc123", "fff999")))

    def test_one_dex_file_of_another_build_is_refused(self):
        self.refused("does not belong to base/dex/classes2.dex", self.bundle(**{"base/dex/classes2.dex": dex("fff999")}))

    def test_code_without_r8_is_refused(self):
        self.refused("built without R8", self.bundle(**{"base/dex/classes.dex": b"dex\n039\0plain"}))
        self.refused("built without R8", self.bundle(**{"base/dex/classes.dex": dex(None)}))

    def test_a_mapping_that_renames_nothing_is_refused(self):
        self.refused("obfuscation is off", self.bundle(mapping=MAPPING.replace("data.a:", "data.CameraStore:")))

    def test_a_package_without_code_is_refused(self):
        self.refused("no DEX file", self.package("empty.aab", {check_mapping.IN_BUNDLE: MAPPING}))

    def test_an_apk_with_the_mapping_beside_it(self):
        apk = self.package("app.apk", {"classes.dex": dex()})
        mapping = self.folder / "mapping.txt"
        mapping.write_bytes(MAPPING.encode())
        self.assertEqual(self.run_main(apk, str(mapping))[0], 0)
        self.refused("app.apk", apk, str(self.folder / "missing.txt"))
        self.refused("holds no mapping file", apk)


if __name__ == "__main__":
    unittest.main()
