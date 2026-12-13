import importlib.util
import tempfile
import unittest
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("rea_inspect", Path(__file__).parents[1] / "scripts" / "rea_inspect.py")
rea = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rea)


class FormatDetectionTests(unittest.TestCase):
    def test_truncated_elf_magic(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "truncated.so"
            path.write_bytes(b"\x7fELF")
            self.assertEqual(rea.detect_format(b"\x7fELF", path), ("ELF/invalid", None))

    def test_elf64_arm64(self):
        head = bytearray(64)
        head[:7] = b"\x7fELF\x02\x01\x01"
        head[18:20] = (183).to_bytes(2, "little")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "libsample.so"
            path.write_bytes(head)
            self.assertEqual(rea.detect_format(bytes(head), path), ("ELF64-little", "aarch64"))

    def test_pe64_machine_detection(self):
        head = bytearray(512)
        head[:2] = b"MZ"
        head[0x3c:0x40] = (0x80).to_bytes(4, "little")
        head[0x80:0x84] = b"PE\x00\x00"
        head[0x84:0x86] = (0x8664).to_bytes(2, "little")
        head[0x98:0x9a] = (0x20b).to_bytes(2, "little")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sample.dll"
            path.write_bytes(head)
            self.assertEqual(rea.detect_format(bytes(head), path), ("PE32+", "x86_64"))

    def test_macho_arm64(self):
        head = bytearray(32)
        head[:4] = b"\xcf\xfa\xed\xfe"
        head[4:8] = (0x0100000c).to_bytes(4, "little")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sample.dylib"
            path.write_bytes(head)
            self.assertEqual(rea.detect_format(bytes(head), path), ("Mach-O-64", "arm64"))

    def test_javascript_without_extension(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "target.bin"
            data = b"var __webpack_require__=1; module.exports=require('react');"
            path.write_bytes(data)
            self.assertEqual(rea.detect_format(data, path)[0], "JavaScript")

    def test_javascript_bundle_hints(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "bundle.js"
            path.write_text("var __webpack_require__=1; const x=require('react');\n//# sourceMappingURL=bundle.js.map")
            result = rea.analyze(path, strings_limit=0)
            self.assertEqual(result["target"]["format"], "JavaScript")
            self.assertIn("webpack", result["javascript"]["bundle_markers"])
            self.assertIn("react", result["javascript"]["module_specifiers"])
            self.assertEqual(result["javascript"]["source_map_reference"], "bundle.js.map")

    def test_wasm_and_pe(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "module.bin"
            self.assertEqual(rea.detect_format(b"\x00asm\x01\x00\x00\x00", path)[0], "WebAssembly")
            self.assertEqual(rea.detect_format(b"MZ" + b"\x00" * 10, path)[0], "DOS executable")

    def test_apk_inventory(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sample.apk"
            import zipfile
            with zipfile.ZipFile(path, "w") as zf:
                zf.writestr("AndroidManifest.xml", b"manifest")
                zf.writestr("classes.dex", b"dex\n035\0")
                zf.writestr("lib/arm64-v8a/libsample.so", b"\x7fELF")
                zf.writestr("assets/index.android.bundle", b"bundle")
            result = rea.analyze(path, strings_limit=0)
            self.assertEqual(result["target"]["format"], "APK/ZIP")
            self.assertEqual(result["apk"]["dex_files"], ["classes.dex"])
            self.assertIn("lib/arm64-v8a/libsample.so", result["apk"]["native_libraries"])
            self.assertIn("assets/index.android.bundle", result["apk"]["javascript_assets"])

    def test_strings_cross_chunk_boundary(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "large.bin"
            path.write_bytes(b"\x00" * (rea.CHUNK - 2) + b"cross-boundary-string" + b"\x00")
            strings = rea.collect_strings(path, 10)
            self.assertTrue(any(x["text"] == "cross-boundary-string" for x in strings))

    def test_long_string_crosses_chunk_boundary(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "long.bin"
            path.write_bytes(b"\x00" * (rea.CHUNK - 50) + b"A" * 200 + b"\x00")
            strings = rea.collect_strings(path, 10)
            self.assertTrue(any(x["text"] == "A" * 200 for x in strings))
            self.assertEqual(next(x["file_offset"] for x in strings if x["text"] == "A" * 200), rea.CHUNK - 50)

    def test_va_to_file_offset(self):
        segments = [{"vaddr": 0x1000, "filesz": 0x200, "offset": 0x400}]
        self.assertEqual(rea.file_offset_for_va(segments, 0x1010), 0x410)
        self.assertIsNone(rea.file_offset_for_va(segments, 0x1300))


if __name__ == "__main__":
    unittest.main()
