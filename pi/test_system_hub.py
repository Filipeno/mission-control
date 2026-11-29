import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from system_hub import _ago_h, _uptime_s, _parse_series


class SystemHubTests(unittest.TestCase):
    def test_ago_h_minutes(self):
        self.assertEqual(_ago_h(0.5), "30 min ago")
        self.assertEqual(_ago_h(0.02), "1 min ago")

    def test_ago_h_hours(self):
        self.assertEqual(_ago_h(24), "24 h ago")
        self.assertEqual(_ago_h(12.5), "12 h ago")

    def test_ago_h_days(self):
        self.assertEqual(_ago_h(48), "2 d ago")
        self.assertEqual(_ago_h(36), "36 h ago")

    def test_uptime_s_hours(self):
        self.assertEqual(_uptime_s("24"), 86400)  # 24 hours = 86400 seconds
        self.assertEqual(_uptime_s("1.5"), 5400)   # 1.5 hours = 5400 seconds

    def test_uptime_s_invalid(self):
        self.assertIsNone(_uptime_s("invalid"))
        self.assertIsNone(_uptime_s(None))

    def test_parse_series_simple(self):
        data = {"response": [{"time": "2026-01-01", "value": 100}, {"time": "2026-01-02", "value": 200}]}
        result = _parse_series(data)
        self.assertEqual(result, [("2026-01-01", 100.0), ("2026-01-02", 200.0)])

    def test_parse_series_nested(self):
        data = {"response": {"values": [{"time": "2026-01-01", "value": 100}]}}
        result = _parse_series(data)
        self.assertEqual(result, [("2026-01-01", 100.0)])

    def test_parse_series_list_of_pairs(self):
        data = {"response": [["2026-01-01", 100], ["2026-01-02", 200]]}
        result = _parse_series(data)
        self.assertEqual(result, [("2026-01-01", 100.0), ("2026-01-02", 200.0)])


if __name__ == "__main__":
    unittest.main()
