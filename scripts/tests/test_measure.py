"""Tests of the helpers of the scripts which need no game: python3 -m unittest discover -s scripts/tests."""
import pathlib
import socket
import sys
import tempfile
import threading
import time
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.dont_write_bytecode = True
sys.path[:0] = [str(ROOT / "scripts" / "perf"), str(ROOT / "scripts" / "lib"), str(ROOT / "scripts" / "server-test")]

import compare  # noqa: E402
import fsnap  # noqa: E402
import jfr_summary  # noqa: E402
import loader  # noqa: E402
import netproxy  # noqa: E402


class Snapshots(unittest.TestCase):
    def test_counts_bytes_and_changes_by_category(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            (root / "logs").mkdir()
            (root / "logs" / "latest.log").write_text("abc")
            (root / "world" / "data").mkdir(parents=True)
            (root / "world" / "data" / "trunkline.dat").write_text("12345")
            before = fsnap.snapshot(root)
            totals = fsnap.totals(before)
            self.assertEqual(totals["logs"]["bytes"], 3)
            self.assertEqual(totals["trunkline data"]["files"], 1)
            self.assertEqual(totals["all"]["bytes"], 8)
            (root / "logs" / "latest.log").unlink()
            (root / "world" / "data" / "trunkline.dat").write_text("1234567")
            (root / "new").write_text("x")
            changed = fsnap.difference(before, fsnap.snapshot(root))
            self.assertEqual(changed["all"]["created"], 1)
            self.assertEqual(changed["all"]["removed"], 1)
            self.assertEqual(changed["all"]["rewritten"], 1)
            self.assertEqual(changed["all"]["bytesGrown"], 2 + 1 - 3)


class Proxy(unittest.TestCase):
    def test_counts_both_directions(self):
        server = socket.socket()
        server.bind(("127.0.0.1", 0))
        server.listen(1)

        def echo_twice():
            connection, _ = server.accept()
            with connection:
                data = connection.recv(100)
                connection.sendall(data + data)

        threading.Thread(target=echo_twice, daemon=True).start()
        proxy = netproxy.Proxy(0, server.getsockname()[1]).start()
        try:
            with socket.create_connection(("127.0.0.1", proxy.port), timeout=10) as client:
                client.sendall(b"hello")
                received = b""
                while len(received) < 10:
                    part = client.recv(100)
                    self.assertTrue(part)
                    received += part
            deadline = time.time() + 5
            while proxy.totals()["toClient"] < 10 and time.time() < deadline:
                time.sleep(0.05)
            self.assertEqual(received, b"hellohello")
            self.assertEqual((proxy.totals()["toServer"], proxy.totals()["toClient"]), (5, 10))
        finally:
            proxy.close()
            server.close()


class Verdicts(unittest.TestCase):
    def test_flags_only_repeatable_and_large_differences(self):
        self.assertTrue(compare.verdict([10, 11], [14, 15], 0.2, False)[1])
        self.assertFalse(compare.verdict([10, 15], [14, 15], 0.2, False)[1])  # inside the baseline's range
        self.assertFalse(compare.verdict([0.10], [0.14], 0.2, False)[1])  # below the floor
        self.assertFalse(compare.verdict([100], [105], 0.2, False)[1])  # below ten per cent
        self.assertTrue(compare.verdict([20], [15], 0.5, True)[1])  # fewer ticks a second
        self.assertEqual(compare.verdict([], [1], 0.2, False), ("not measured", False))


class Durations(unittest.TestCase):
    def test_reads_jfr_durations(self):
        self.assertAlmostEqual(jfr_summary.duration_ms("PT0.012S"), 12)
        self.assertAlmostEqual(jfr_summary.duration_ms("PT1M2S"), 62000)
        self.assertEqual(jfr_summary.duration_ms(None), 0)


class Folders(unittest.TestCase):
    def test_only_folders_of_this_round_are_removed(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaises(SystemExit):
                loader.remove_own(folder)
            self.assertTrue(pathlib.Path(folder).is_dir())
        self.assertFalse(loader.inside_work(ROOT / ".work"))
        self.assertTrue(loader.inside_work(ROOT / ".work" / "x"))


if __name__ == "__main__":
    unittest.main()
