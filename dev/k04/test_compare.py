import unittest
from unittest.mock import Mock
from copy import deepcopy

from replay import CASES, DATA, Comparison, align


class Alignment(unittest.TestCase):
    def setUp(self):
        self.run_info = dict(DATA, status="SUCCEEDED", bindingRevision=2, contractHash="hash", totalCases=3)
        self.binding = dict(bindingRevision="2", contractHash="hash")
        self.rows = [dict(caseId=str(i), ordinal=i, expectedOutput=c["expectedOutput"])
                     for i, c in enumerate(CASES, 1)]

    def test_order(self):
        self.assertEqual(self.rows, align(self.run_info, self.binding, self.rows[::-1]))

    def test_wrong_source(self):
        for key, value in dict(datasetRevision=2, datasetKey="other", version=2, capabilityId="unknown",
                               bindingRevision=3, contractHash="other", minimumScore=.5, status="RUNNING").items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                align({**self.run_info, key: value}, self.binding, self.rows)

    def test_incomplete_or_duplicate(self):
        for rows in [self.rows[:-1], self.rows + self.rows[:1], self.rows[:2] + self.rows[:1],
                     self.rows[:2] + [dict(self.rows[2], caseId="1")],
                     self.rows[:2] + [dict(self.rows[2], expectedOutput={})]]:
            with self.assertRaises(ValueError):
                align(self.run_info, self.binding, rows)

    def test_mismatched_case_id(self):
        comp = Comparison.__new__(Comparison)
        receipt = dict(self.binding, version=1)
        comp.entries = [(receipt, "/api/v1/apps/product-a/admin/evaluations/runs/run")] * 2
        changed = deepcopy(self.rows)
        changed[0]["caseId"] = "foreign"
        run = dict(self.run_info, evaluationRunId="run")
        comp.api = Mock(side_effect=[dict(historyComplete=True, current=receipt, history=[]),
                                     run, self.rows, run, changed])
        with self.assertRaises(ValueError):
            comp.snapshot()


if __name__ == "__main__":
    unittest.main()
