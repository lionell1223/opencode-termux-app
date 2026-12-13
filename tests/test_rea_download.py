import importlib.util
import unittest
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("rea_download", Path(__file__).parents[1] / "scripts" / "download_rea_target.py")
rea = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rea)

class PublicUrlValidationTests(unittest.TestCase):
    def test_rejects_plain_http(self):
        with self.assertRaises(ValueError):
            rea.validate_public_https_url("http://8.8.8.8/target.so")

    def test_rejects_embedded_credentials(self):
        with self.assertRaises(ValueError):
            rea.validate_public_https_url("https://user:pass@example.com/target.so")

    def test_rejects_loopback_and_private_addresses(self):
        for address in ("127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.169.254", "::1"):
            with self.subTest(address=address):
                url = "https://[" + address + "]/target.bin" if ":" in address else "https://" + address + "/target.bin"
                with self.assertRaises(ValueError):
                    rea.validate_public_https_url(url)

    def test_accepts_public_ip_literal(self):
        self.assertEqual(rea.validate_public_https_url("https://8.8.8.8/target.bin"), "https://8.8.8.8/target.bin")

if __name__ == "__main__":
    unittest.main()
