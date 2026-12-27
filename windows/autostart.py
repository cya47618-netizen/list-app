# -*- coding: utf-8 -*-
"""开机自启（Windows）：写注册表 HKCU\\...\\Run，可开关。

- 只写当前用户（HKCU），不需要管理员权限。
- 源码运行时自启命令 = pythonw.exe list_app.py；
  PyInstaller 打包成 exe 后 = exe 本身路径。
- 非 Windows 平台所有函数安全返回 False，不报错（方便跨平台测试）。
"""
from __future__ import annotations

import os
import sys

APP_NAME = "ListApp"
RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"


def autostart_command() -> str:
    """生成自启命令字符串。"""
    if getattr(sys, "frozen", False):
        # PyInstaller 打包后的 exe
        return f'"{sys.executable}"'
    here = os.path.dirname(os.path.abspath(__file__))
    pythonw = os.path.join(os.path.dirname(sys.executable), "pythonw.exe")
    exe = pythonw if os.path.exists(pythonw) else sys.executable
    return f'"{exe}" "{os.path.join(here, "list_app.py")}"'


def is_windows() -> bool:
    return sys.platform.startswith("win")


def is_enabled() -> bool:
    if not is_windows():
        return False
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as key:
            value, _ = winreg.QueryValueEx(key, APP_NAME)
            return bool(value)
    except (OSError, ImportError):
        return False


def set_enabled(enabled: bool) -> bool:
    """开启/关闭开机自启。成功返回 True。"""
    if not is_windows():
        return False
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0,
                            winreg.KEY_SET_VALUE) as key:
            if enabled:
                winreg.SetValueEx(key, APP_NAME, 0, winreg.REG_SZ,
                                  autostart_command())
            else:
                try:
                    winreg.DeleteValue(key, APP_NAME)
                except FileNotFoundError:
                    pass  # 本来就没开，关闭视为成功
        return True
    except (OSError, ImportError):
        return False
