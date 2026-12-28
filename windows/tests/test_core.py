# -*- coding: utf-8 -*-
"""核心逻辑测试：python -m unittest discover -s tests -v"""
import os
import sys
import tempfile
import unittest
from datetime import date, datetime

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import core  # noqa: E402


def bj(y, mo, d, h, mi=0, s=0):
    return datetime(y, mo, d, h, mi, s, tzinfo=core.BEIJING)


class TestPlan(unittest.TestCase):
    def setUp(self):
        self.rounds = (
            core.Round("block-a", "学习时段一", "09:00", "10:00", "学习任务", "记录结果"),
            core.Round("block-b", "学习时段二", "14:00", "15:00", "练习任务", "记录结果"),
        )
        core.configure_schedule(self.rounds, date(2026, 1, 1), 10)

    def tearDown(self):
        core.configure_schedule((), None, 0)

    def test_schedule_configuration(self):
        self.assertEqual(len(core.DEFAULT_ROUNDS), 2)
        self.assertEqual(core.DEFAULT_ROUNDS[1].minutes, 60)

    def test_round_at_and_next(self):
        self.assertEqual(core.round_at(bj(2026, 1, 2, 14, 30)).key, "block-b")
        self.assertIsNone(core.round_at(bj(2026, 1, 2, 12, 30)))
        r, start = core.next_round(bj(2026, 1, 2, 12, 30))
        self.assertEqual((r.key, start.hour), ("block-b", 14))
        self.assertIsNone(core.next_round(bj(2026, 1, 2, 22, 0)))

    def test_remaining_and_status(self):
        moment = bj(2026, 1, 2, 14, 15)
        pol = core.round_at(moment)
        self.assertEqual(core.round_remaining_seconds(moment, pol), 2700)
        self.assertIn("学习时段二", core.status_text(moment))
        self.assertIn("还剩", core.status_text(moment))

    def test_tokyo_input_converted(self):
        moment = datetime(2026, 1, 2, 15, 30, tzinfo=core.TOKYO)
        self.assertEqual(core.round_at(moment).key, "block-b")

    def test_plan_days(self):
        self.assertEqual(core.plan_day_index(date(2026, 1, 1)), 1)
        self.assertEqual(core.plan_day_index(date(2026, 1, 10)), 10)
        self.assertIsNone(core.plan_day_index(date(2026, 1, 11)))
        self.assertEqual(core.plan_progress_percent(date(2026, 1, 5)), 50)

    def test_verdict_uses_template_round_total(self):
        self.assertEqual(core.verdict(3, 5), "已完成 3 / 5 轮")
        self.assertEqual(core.verdict(7, 7), "已完成 7 / 7 轮")


class TestFocusTimer(unittest.TestCase):
    def test_countdown(self):
        t = core.FocusTimer(total_seconds=600, mode="down")
        t.start(100.0)
        self.assertEqual(t.display_seconds(160.0), 540)
        self.assertAlmostEqual(t.progress(400.0), 0.5)
        t.pause(400.0)
        self.assertEqual(t.display_seconds(9999.0), 300)  # 暂停冻结

    def test_countup_and_finish_once(self):
        t = core.FocusTimer(total_seconds=60, mode="up")
        t.start(0.0)
        self.assertEqual(t.display_seconds(30.0), 30)
        self.assertFalse(t.tick(59.0))
        self.assertTrue(t.tick(60.0))    # 到时触发一次
        self.assertFalse(t.tick(61.0))   # 不重复触发
        self.assertTrue(t.finished)

    def test_reset_custom(self):
        t = core.FocusTimer()
        t.reset(total_seconds=35 * 60, mode="up")
        self.assertEqual((t.total_seconds, t.mode), (2100, "up"))


class TestReviewAndState(unittest.TestCase):
    def test_ebbinghaus(self):
        log = {"2026-01-04": ["topic one"], "2026-01-02": ["topic two"],
               "2026-01-03": ["not due"]}
        due = core.ebbinghaus_due(log, date(2026, 1, 5))
        self.assertEqual([(g, d) for g, d, _ in due],
                         [(1, "2026-01-04"), (3, "2026-01-02")])

    def test_state_roundtrip(self):
        st = core.State()
        st.checkins["2026-01-01"] = ["block-a"]
        st.plans.append({"title": "个人任务", "period": "day",
                         "date": "2026-01-01", "start": "09:00",
                         "end": "10:00", "done": False})
        st.plan_imports.append("example-plan-v1")
        st.custom_tasks.append({"title": "自定义任务", "when": "2026-01-01 19:00",
                                "done": False, "reminded": False})
        with tempfile.TemporaryDirectory() as td:
            path = os.path.join(td, "data", "state.json")
            core.save_state(path, st)
            back = core.load_state(path)
        self.assertEqual(back.checkins, st.checkins)
        self.assertEqual(back.plans, st.plans)
        self.assertEqual(back.plan_imports, st.plan_imports)
        self.assertEqual(back.custom_tasks[0]["title"], "自定义任务")

    def test_backup_state_recovers_when_main_file_is_corrupt(self):
        with tempfile.TemporaryDirectory() as td:
            path = os.path.join(td, "state.json")
            st = core.State()
            st.custom_tasks.append({"title": "保留日程", "when": "2026-01-01T19:00",
                                    "done": False, "reminded": False})
            core.save_state(path, st)
            with open(path, "w", encoding="utf-8") as f:
                f.write("{损坏")
            back = core.load_state(path)
            self.assertEqual(back.custom_tasks[0]["title"], "保留日程")

    def test_corrupt_state_falls_back(self):
        with tempfile.TemporaryDirectory() as td:
            path = os.path.join(td, "state.json")
            with open(path, "w", encoding="utf-8") as f:
                f.write("{不是json")
            self.assertEqual(core.load_state(path).checkins, {})

    def test_invalid_state_types_are_sanitized(self):
        state = core.State.from_json(
            '{"checkins":[],"custom_tasks":[{},"bad"],"plans":[{"title":"计划"},"bad"],'
            '"plan_imports":["example-plan-v1",4],'
            '"study_log":{"2026-01-01":"bad"},'
            '"settings":{"focus_minutes":9999,"focus_mode":"bad"}}'
        )
        self.assertEqual(state.checkins, {})
        self.assertEqual(state.custom_tasks, [{}])
        self.assertEqual(state.plans, [{"title": "计划"}])
        self.assertEqual(state.plan_imports, ["example-plan-v1"])
        self.assertEqual(state.study_log, {})
        self.assertEqual(state.settings["focus_minutes"], 600)
        self.assertEqual(state.settings["focus_mode"], "down")

    def test_due_custom_tasks(self):
        tasks = [
            {"title": "到点", "when": "2026-01-01 14:00", "done": False, "reminded": False},
            {"title": "到点ISO", "when": "2026-01-01T14:30", "done": False, "reminded": False},
            {"title": "没到", "when": "2026-01-01 20:00", "done": False, "reminded": False},
            {"title": "已提醒", "when": "2026-01-01 13:00", "done": False, "reminded": True},
        ]
        due = core.due_custom_tasks(tasks, bj(2026, 1, 1, 14, 30))
        self.assertEqual([t["title"] for t in due], ["到点", "到点ISO"])


if __name__ == "__main__":
    unittest.main()
