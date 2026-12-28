"""Synthetic evidence only, no adb or external network."""
import io
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

from check_signed_candidate import sample_app_sockets, socket_summary, traffic_delta
from r7a_sync_fixture import LOG_MARKER, check_logs


class EvidenceTest(unittest.TestCase):
    def test_no_addresses_or_ports_in_output(self):
        rows = ("tcp 0100007F:48F1\nudp 08080808:01BB\ntcp 00000000:0000\n"
                "tcp6 0000000000000000FFFF00000100007F:1234\n"
                "udp6 00000000000000000000000001000000:1234")
        self.assertEqual(socket_summary(rows), {
            "connected": 4, "byScope": {"tcp-loopback": 1, "udp-global": 1, "tcp6-loopback": 1, "udp6-loopback": 1},
        })

    def test_unsupported_and_empty_are_distinct(self):
        with patch("check_signed_candidate.shell", side_effect=["", "invalid"]):
            self.assertIsNone(sample_app_sockets("1234"))
            self.assertIsNone(sample_app_sockets("12000; exit"))
            self.assertEqual(sample_app_sockets("10244")["connected"], 0)
            self.assertIsNone(sample_app_sockets("10244"))

    def test_upgrade_delta_excludes_previous_usage(self):
        before = dict(rows=2, rxBytes=2300, txBytes=4000)
        after = dict(rows=3, rxBytes=2600, txBytes=4300)
        self.assertEqual(traffic_delta(before, after), dict(rxBytes=300, txBytes=300))
        for invalid in (None, after, dict(before, txBytes=4040)):
            self.assertIsNone(traffic_delta(invalid, before))
        self.assertIsNone(traffic_delta(before, dict(before, rows=0)))

    def test_missing_control_and_leaked_secrets_fail_without_reprinting(self):
        events = ["r7a-start-protectNetworkMessages", "r2-timber-control", "r2-xlog-control", "r2-logcat-control"]
        with redirect_stdout(io.StringIO()) as output:
            check_logs("protectNetworkMessages", events)
            for invalid in (events[1:], events[:-1], events + [LOG_MARKER], events + ["fixture-private"]):
                with self.assertRaises(SystemExit) as failure:
                    check_logs("protectNetworkMessages", invalid)
                self.assertNotIn(LOG_MARKER, str(failure.exception))
        self.assertNotIn(LOG_MARKER, output.getvalue())


if __name__ == "__main__":
    unittest.main()
