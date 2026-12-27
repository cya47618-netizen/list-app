# -*- coding: utf-8 -*-
"""开机自启逻辑测试（非 Windows 上验证安全降级，不写注册表）。"""
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import autostart  # noqa: E402


class TestAutostart(unittest.TestCase):
    def test_command_points_to_app(self):
        cmd = autostart.autostart_command()
        self.assertIn("list_app.py", cmd)
        self.assertTrue(cmd.startswith('"'))

    def test_non_windows_safe(self):
        if autostart.is_windows():
            self.skipTest("Windows 上不测降级分支（避免真写注册表）")
        self.assertFalse(autostart.is_enabled())
        self.assertFalse(autostart.set_enabled(True))
        self.assertFalse(autostart.set_enabled(False))


if __name__ == "__main__":
    unittest.main()
