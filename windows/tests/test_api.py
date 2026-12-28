# -*- coding: utf-8 -*-
"""桥接层测试（不启动 GUI）：数据往返、状态推送、退出逻辑。"""
import json
import os
import sys
import tempfile
import unittest
import unittest.mock as mock

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import list_app  # noqa: E402
import core  # noqa: E402


class TestApi(unittest.TestCase):
    def setUp(self):
        self.td = tempfile.TemporaryDirectory()
        self.old = list_app.STATE_PATH
        list_app.STATE_PATH = os.path.join(self.td.name, "data", "state.json")
        core.configure_schedule((), None, 0)
        self.api = list_app.Api()

    def tearDown(self):
        list_app.STATE_PATH = self.old
        core.configure_schedule((), None, 0)
        self.td.cleanup()

    def test_state_roundtrip_with_slot_notes(self):
        payload = {
            "checkins": {"2026-01-01": ["block-a", "block-b"]},
            "custom_tasks": [{"title": "自定义任务", "when": "2026-01-01T19:00",
                              "done": False, "reminded": False}],
            "plans": [{"title": "周计划任务", "period": "week",
                       "date": "2025-12-29", "start": "09:00", "end": "10:00",
                       "detail": "订正 10 道", "done": False}],
            "plan_imports": ["example-plan-v1"],
            "study_log": {"2026-01-01": ["主题一：完成 10 道练习"]},
            "slot_notes": {"2026-01-01": {"block-b": "记录需要回顾的内容"}},
            "settings": {"focus_minutes": 90, "focus_mode": "up"},
        }
        self.assertTrue(self.api.save_state(json.dumps(payload, ensure_ascii=False)))
        back = json.loads(self.api.get_state())
        self.assertEqual(back["checkins"], payload["checkins"])
        self.assertEqual(back["plans"], payload["plans"])
        self.assertEqual(back["plan_imports"], payload["plan_imports"])
        self.assertEqual(back["slot_notes"], payload["slot_notes"])
        self.assertEqual(back["settings"]["focus_minutes"], 90)

    def test_bad_json_rejected_not_crash(self):
        self.assertFalse(self.api.save_state("{不是json"))

    def test_status_push_pull(self):
        self.api.set_status("学习时段 · 还剩 1小时", "2/6 轮 · 还差 2 轮达标")
        s = self.api.get_status()
        self.assertIn("学习时段", s["text"])
        self.assertIn("2/6", s["sub"])

    def test_show_main_without_window_safe(self):
        self.api.show_main()

    def test_status_say_cache(self):
        self.api.set_status("学习时段 · 还剩 1小时", "2/6 轮", "专注加油")
        self.assertEqual(self.api.get_status()["say"], "专注加油")

    def test_quit_app_idempotent_without_windows(self):
        self.api.quit_app()
        self.api.quit_app()
        self.assertTrue(self.api.quitting)

    def test_quit_app_closes_window_once(self):
        import unittest.mock as mock
        self.api._main_window = mock.Mock()
        self.api.quit_app()
        self.api.quit_app()
        self.api._main_window.destroy.assert_called_once_with()

    def test_native_window_is_not_exposed_to_javascript_bridge(self):
        self.assertFalse(hasattr(self.api, "main_window"))

    def test_first_run_creates_private_plan_config_from_example(self):
        private_path = os.path.join(self.td.name, "data", "plans.json")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            template = self.api.get_plan_template()
        self.assertTrue(os.path.isfile(private_path))
        self.assertEqual(len(template["phases"][0]["rounds"]), len(core.DEFAULT_ROUNDS))
        self.assertIsNotNone(template["start_date"])
        self.assertEqual(template["template_id"], "generic-plan-v2")
        self.assertEqual(template["total_days"], 30)
        self.assertEqual(template["phases"][0]["rounds"][0]["title"], "学习轮次一")

    def test_invalid_private_plan_is_reported_without_replacing_it(self):
        private_path = os.path.join(self.td.name, "data", "plans.json")
        os.makedirs(os.path.dirname(private_path), exist_ok=True)
        with open(private_path, "w", encoding="utf-8") as file:
            file.write("{invalid")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            with self.assertRaises(ValueError):
                list_app.load_user_plan_template()
        with open(private_path, "r", encoding="utf-8") as file:
            self.assertEqual(file.read(), "{invalid")

    def test_import_plan_template_saves_private_template_and_replaces_generated_plans(self):
        private_template = os.path.join(self.td.name, "data", "plans.json")
        previous_state_path = list_app.STATE_PATH
        list_app.STATE_PATH = os.path.join(self.td.name, "data", "state.json")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_template):
            template = self.api.get_plan_template()
        template["template_id"] = "imported-local-template"
        template["phases"][0]["rounds"][0]["title"] = "导入后的安排"
        state = core.State(
            plans=[
                {"id": "generated", "importId": "example-plan-v1"},
                {"id": "personal-calendar-item", "title": "保留日程"},
            ],
            plan_imports=["example-plan-v1"],
        )
        core.save_state(list_app.STATE_PATH, state)
        try:
            with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_template):
                result = self.api.import_plan_template(json.dumps(template, ensure_ascii=False))
                stored_template = list_app.load_user_plan_template()
            stored_state = core.load_state(list_app.STATE_PATH)
        finally:
            list_app.STATE_PATH = previous_state_path
        self.assertTrue(result["ok"])
        self.assertEqual(stored_template["template_id"], "imported-local-template")
        self.assertEqual(stored_state.plans, [{"id": "personal-calendar-item", "title": "保留日程"}])
        self.assertEqual(stored_state.plan_imports, [])

    def test_template_accepts_one_and_ninety_days_and_rejects_out_of_range(self):
        private_path = os.path.join(self.td.name, "data", "plans.json")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            template = self.api.get_plan_template()
            one_day = dict(template, template_id="one-day", phases=[dict(template["phases"][0], days=1)])
            ninety_days = dict(template, template_id="ninety-days", phases=[dict(template["phases"][0], days=90)])
            too_many = dict(template, template_id="too-many", phases=[dict(template["phases"][0], days=91)])
            self.assertTrue(self.api.import_plan_template(json.dumps(one_day))["ok"])
            self.assertTrue(self.api.import_plan_template(json.dumps(ninety_days))["ok"])
            result = self.api.import_plan_template(json.dumps(too_many))
        self.assertFalse(result["ok"])
        self.assertIn("90", result["message"])
        self.assertIn("第 ", result["message"])

    def test_invalid_phase_reports_source_line(self):
        private_path = os.path.join(self.td.name, "data", "plans.json")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            template = self.api.get_plan_template()
        template["phases"][0]["days"] = 0
        text = json.dumps(template, ensure_ascii=False, indent=2)
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            result = self.api.import_plan_template(text)
        self.assertFalse(result["ok"])
        self.assertIn("第 ", result["message"])
        self.assertIn("行", result["message"])

    def test_invalid_later_round_reports_its_own_line(self):
        private_path = os.path.join(self.td.name, "data", "plans.json")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            template = self.api.get_plan_template()
        template["phases"][1]["rounds"][0]["standard"] = ""
        text = json.dumps(template, ensure_ascii=False, indent=2)
        expected_line = next(
            index for index, line in enumerate(text.splitlines(), start=1)
            if '"standard": ""' in line
        )
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            result = self.api.import_plan_template(text)
        self.assertFalse(result["ok"])
        self.assertIn("第 {} 行".format(expected_line), result["message"])

    def test_imports_compressed_ninety_day_multiphase_template(self):
        fixture = os.path.join(os.path.dirname(__file__), "fixtures", "plans.compact.json")
        with open(fixture, "r", encoding="utf-8") as source:
            text = source.read()
        private_path = os.path.join(self.td.name, "data", "plans.json")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            result = self.api.import_plan_template(text)
            imported = list_app.load_user_plan_template()
        self.assertTrue(result["ok"], result.get("message"))
        self.assertEqual(imported["total_days"], 90)
        self.assertEqual([phase["name"] for phase in imported["phases"]],
                         ["基础阶段", "强化阶段", "复盘阶段"])

    def test_invalid_plan_import_does_not_replace_private_template(self):
        private_path = os.path.join(self.td.name, "data", "plans.json")
        with mock.patch.object(list_app, "PLAN_TEMPLATE_PATH", private_path):
            original = self.api.get_plan_template()
            result = self.api.import_plan_template("{invalid")
            stored = list_app.load_user_plan_template()
        self.assertFalse(result["ok"])
        self.assertEqual(stored, original)


if __name__ == "__main__":
    unittest.main()
