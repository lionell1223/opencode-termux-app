#!/usr/bin/env python3
"""Offline orchestration tests for the Android native r2ghidra installer."""
from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
INSTALLER = ROOT / "app/src/main/assets/opencode-agent/bin/rea-native-setup.sh"
DECOMPILE = ROOT / "app/src/main/assets/opencode-agent/bin/rea-decompile"


class NativeR2GhidraSetupTests(unittest.TestCase):
    def test_installer_builds_native_plugin_without_java(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            bindir = temp / "bin"
            bindir.mkdir()
            marker = temp / "plugin-ready"

            def stub(name: str, body: str) -> None:
                path = bindir / name
                path.write_text("#!/bin/sh\n" + body)
                path.chmod(0o755)

            stub("apk", "exit 0\n")
            stub("uname", "echo aarch64\n")
            stub("c++", "exit 0\n")
            stub(
                "r2",
                'case "$*" in\n'
                '  *"-v"*) echo "radare2 6.2.6";;\n'
                '  *"-H R2_PREFIX"*) echo "/usr";;\n'
                f'  *"pdg?"*) [ -f "{marker}" ] && echo "Usage: pdg  # Native Ghidra decompiler plugin";;\n'
                "esac\n",
            )
            stub(
                "git",
                'dest=""\nfor arg in "$@"; do dest="$arg"; done\n'
                'mkdir -p "$dest"\n'
                'printf "#!/bin/sh\\nexit 0\\n" > "$dest/preconfigure"\n'
                'printf "#!/bin/sh\\nexit 0\\n" > "$dest/configure"\n'
                'chmod +x "$dest/preconfigure" "$dest/configure"\n',
            )
            stub(
                "make",
                f'[ "$1" = "install" ] && touch "{marker}"\nexit 0\n',
            )
            env = os.environ.copy()
            env["PATH"] = str(bindir) + os.pathsep + env["PATH"]
            env["TMPDIR"] = str(temp)
            env["REA_TEST_PLUGIN_MARKER"] = str(marker)
            result = subprocess.run(
                ["sh", str(INSTALLER)],
                cwd=ROOT,
                env=env,
                text=True,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                timeout=30,
            )
            self.assertEqual(result.returncode, 0, result.stdout)
            self.assertIn("r2ghidra ready", result.stdout)
            self.assertTrue(marker.is_file())
            self.assertNotIn("java -version", result.stdout)

    def test_decompile_rejects_non_hex_address_before_launch(self):
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / "sample.so"
            target.write_bytes(b"not executed")
            result = subprocess.run(
                ["sh", str(DECOMPILE), str(target), "0xzz"],
                text=True,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                timeout=10,
            )
            self.assertEqual(result.returncode, 2)
            self.assertIn("invalid hexadecimal address", result.stdout)


if __name__ == "__main__":
    unittest.main()
