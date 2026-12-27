import unittest
from collections import Counter

from check_audit_history import pending, validate, validate_remaining


class AuditHistoryTest(unittest.TestCase):
    def setUp(self):
        self.first = ["1", "a", "b", "feature", "One.kt", "P-001"]
        self.last = ["2", "c", "c", "fix", "Two.kt", "P-002"]
        self.files = Counter(["One.kt", "Two.kt"])

    def check(self, rows):
        validate(rows, list("abc"), self.files, {"P-001", "P-002"})

    def test_all_commits(self):
        self.check([self.first, self.last])

    def test_no_missing_duplicate_or_reversed_ranges(self):
        for rows in ([], [self.first], [self.last], [self.first, self.first, self.last], [self.last, self.first]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                self.check(rows)

    def test_sources_and_packages_must_resolve(self):
        for i, value in ((2, "missing"), (4, "gone.kt"), (5, "P-999"), (5, "")):
            row = self.first.copy()
            row[i] = value
            with self.subTest(value=value), self.assertRaises(ValueError):
                self.check([row, self.last])
        self.files["One.kt"] += 1
        with self.assertRaises(ValueError):
            self.check([self.first, self.last])

    def test_only_accepted_core_work_drops_out(self):
        items = [dict(id=i, priority="P0", stage=stage, coverage={"V": 1, "C": done})
                 for i, stage, done in (("pending", "R5", 0), ("complete", "R1", 1), ("conditional", "R10", 0))]
        self.assertEqual(["pending"], pending(items, "P0"))
        self.assertEqual([], pending(items, "P1"))

    def test_remaining_table_includes_only_open_items_and_their_decisions(self):
        packages = [
            dict(id="BK-01", priority="P0", stage="R1", coverage={"C": 0}),
            dict(id="BK-02", priority="P0", stage="R1", coverage={"C": 1}),
            dict(id="GPU-01", priority="P2", stage="R10", coverage={"C": 0}),
        ]
        row = "| R1 | BK-01 | Defer | Replay |"
        doc = f"Открыто 2 из 3 пакетов.\n## P0 · 1\n{row}\n## P2 · 1\n| R10 | GPU-01 | Wait | Measure |"
        self.assertEqual(2, validate_remaining(packages, doc))
        for original, wrong in ((row, ""), (row, row + "\n" + row), ("BK-01", "BK-02"),
                                ("R10", "R1"), ("P2 · 1", "P2 · 2"), ("P0", "P1"),
                                ("Defer", ""), ("Measure", ""), ("2 из 3", "1 из 3")):
            with self.subTest(wrong=wrong), self.assertRaises(ValueError):
                validate_remaining(packages, doc.replace(original, wrong))


if __name__ == "__main__":
    unittest.main()
