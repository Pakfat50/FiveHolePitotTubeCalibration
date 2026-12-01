"""Controllerログの保持境界と目標偏差を確認する。"""
import unittest
import numpy as np
from calibration import analyze_intervals


class ControllerLogTest(unittest.TestCase):
    def block(self, pitch=0):
        # 解析6列、保持、点番号、目標Z/A
        rows = np.zeros((100, 10))
        rows[:, 0] = np.arange(100) * 10
        rows[:, 1] = pitch
        rows[:, 3] = 25
        rows[:, 6:8] = 1
        return rows

    def analyze(self, rows, tolerance=.3):
        return analyze_intervals(rows, 'demo.csv', 25, .5, .2, 0, tolerance)

    def test_strict_target_threshold(self):
        self.assertEqual(len(self.analyze(self.block(.299))[0]), 1)
        self.assertEqual(len(self.analyze(self.block(.3))[0]), 0)
        self.assertEqual(len(self.analyze(self.block(.301))[0]), 0)

    def test_hold_and_point_boundaries(self):
        rows = self.block()
        rows[45:55, 6] = 0
        rows[55:, 7] = 2
        points, intervals = self.analyze(rows)
        self.assertEqual(intervals, [(0, 45), (55, 100)])
        self.assertEqual(len(points), 2)

    def test_roll_wrap_and_legacy(self):
        rows = self.block()
        rows[:, 2] = -179.9
        rows[:, 9] = 180
        self.assertEqual(len(self.analyze(rows)[0]), 1)
        self.assertEqual(len(self.analyze(self.block()[:, :6])[0]), 1)
