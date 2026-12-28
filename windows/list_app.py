# -*- coding: utf-8 -*-
"""List · Windows 软件（网页技术套壳版）。

界面与网页版 List 一致：本地 HTML/CSS/JS（web/index.html）由
pywebview 加载，配色排版、私人计划、双时钟、专注时钟、艾宾浩斯复习、
自定义日程 + Kit 提醒、打卡统计全部在网页层实现。

Kit 软件使用单一桌面主窗口，专注状态、打卡、复习和自定义日程
集中在一个清晰界面中；开机自启可开关（注册表 HKCU Run）。

数据：%LOCALAPPDATA%/List/data/state.json，JS 经
pywebview 桥接读写，原子保存，损坏自动降级不崩溃。

运行：pip install pywebview 后双击 run.bat，或 python list_app.py
打包：双击 build.bat（PyInstaller 单文件 exe）
"""
from __future__ import annotations

import os
import json
import re
import sys
import tempfile
import threading
from datetime import date

import autostart
import core
import updater


def base_dir() -> str:
    """资源目录：源码运行时为本文件目录，PyInstaller 打包后为 _MEIPASS。"""
    if getattr(sys, "frozen", False):
        return getattr(sys, "_MEIPASS", os.path.dirname(sys.executable))
    return os.path.dirname(os.path.abspath(__file__))


def data_dir() -> str:
    """统一数据目录；不同启动方式不再保存到不同位置。"""
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        return os.path.join(local_app_data, "List", "data")
    root = os.path.dirname(sys.executable if getattr(sys, "frozen", False)
                          else os.path.abspath(__file__))
    return os.path.join(root, "data")


STATE_PATH = os.path.join(data_dir(), "state.json")
PLAN_TEMPLATE_PATH = os.path.join(data_dir(), "plans.json")


def _write_json(path: str, data: dict) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    fd, temp_path = tempfile.mkstemp(prefix=".plans-", suffix=".tmp",
                                     dir=os.path.dirname(path))
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as output:
            json.dump(data, output, ensure_ascii=False, indent=2)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        os.replace(temp_path, path)
    except OSError:
        try:
            os.remove(temp_path)
        except OSError:
            pass
        raise


def _validate_plan_template(template: object) -> dict:
    if not isinstance(template, dict):
        raise ValueError("本机计划配置必须是 JSON 对象。")
    if "phases" not in template and isinstance(template.get("days"), list):
        legacy_rounds = template.get("rounds", [])
        if (not isinstance(legacy_rounds, list)
                or any(not isinstance(item, dict) for item in legacy_rounds)
                or any(not isinstance(day, dict) for day in template["days"])):
            raise ValueError("每日计划或轮次格式无效。")
        template = dict(template)
        template["phases"] = [
            {
                "name": "阶段 {}".format(index + 1),
                "days": 1,
                "rounds": [
                    dict(item, **(day.get("overrides", {}).get(item.get("key"), {})))
                    for item in legacy_rounds
                ],
            }
            for index, day in enumerate(template["days"])
        ]
    phases = template.get("phases")
    if not isinstance(phases, list) or not phases:
        raise ValueError("plans.json 需要 phases 阶段数组。")
    total_days = 0
    for phase_index, phase in enumerate(phases):
        if not isinstance(phase, dict):
            raise ValueError("phases[{}]: 阶段格式无效。".format(phase_index))
        name, days, rounds = phase.get("name"), phase.get("days"), phase.get("rounds")
        if not isinstance(name, str) or not name.strip():
            raise ValueError("phases[{}]: 阶段名称不能为空。".format(phase_index))
        if isinstance(days, bool) or not isinstance(days, int) or days < 1:
            raise ValueError("phases[{}]: 阶段 days 必须是大于 0 的整数。".format(phase_index))
        total_days += days
        if total_days > 90:
            raise ValueError("phases[{}]: 计划总天数不能超过 90 天。".format(phase_index))
        if not isinstance(rounds, list) or not rounds:
            raise ValueError("phases[{}]: 每个阶段至少需要一个 rounds 轮次。".format(phase_index))
        keys = set()
        for round_index, item in enumerate(rounds):
            context = "phases[{}].rounds[{}]: ".format(phase_index, round_index)
            if not isinstance(item, dict):
                raise ValueError(context + "计划轮次格式无效。")
            key = item.get("key")
            if not isinstance(key, str) or not key or key in keys:
                raise ValueError(context + "阶段轮次标识缺失或重复。")
            keys.add(key)
            for field in ("title", "task", "standard", "start", "end"):
                if not isinstance(item.get(field), str) or not item[field].strip():
                    raise ValueError(context + "计划轮次缺少必要字段：" + field)
            for field in ("start", "end"):
                if not re.fullmatch(r"(?:[01]\d|2[0-3]):[0-5]\d", item[field]):
                    raise ValueError(context + "计划时间格式无效：" + field)
            if item["start"] >= item["end"]:
                raise ValueError(context + "计划结束时间必须晚于开始时间。")
    template_id = template.get("template_id")
    if not isinstance(template_id, str) or not template_id.strip():
        raise ValueError("计划配置缺少 template_id。")
    start_date = template.get("start_date")
    if start_date is None:
        start_date = core.now_beijing().date().isoformat()
        template["start_date"] = start_date
    if not isinstance(start_date, str):
        raise ValueError("计划配置 start_date 必须是 YYYY-MM-DD。")
    try:
        date.fromisoformat(start_date)
    except ValueError as exc:
        raise ValueError("计划开始日期格式应为 YYYY-MM-DD。") from exc
    template["phases"] = phases
    template["total_days"] = total_days
    return template


def _validation_line(text: str, message: str) -> int | None:
    phase_match = re.search(r"phases\[(\d+)\]", message)
    round_match = re.search(r"\.rounds\[(\d+)\]", message)
    field_match = re.search(r"：([a-z_]+)", message)
    if round_match:
        key = field_match.group(1) if field_match else "key"
        phase_index, round_index = int(phase_match.group(1)), int(round_match.group(1))
        ordinal = round_index + 1
        try:
            parsed = json.loads(text)
            ordinal += sum(len(phase.get("rounds", []))
                           for phase in parsed["phases"][:phase_index])
        except (TypeError, KeyError, json.JSONDecodeError):
            pass
    elif phase_match:
        phase_index = int(phase_match.group(1))
        if "阶段名称" in message:
            key = "name"
        elif " days " in message or "计划总天数" in message:
            key = "days"
        else:
            key = "rounds"
        ordinal = phase_index + 1
    elif "开始日期" in message or "start_date" in message:
        key, ordinal = "start_date", 1
    elif "模板标识" in message or "template_id" in message:
        key, ordinal = "template_id", 1
    else:
        key, ordinal = "phases", 1
    matches = list(re.finditer(r'"' + re.escape(key) + r'"\s*:', text))
    if len(matches) >= ordinal:
        match = matches[ordinal - 1]
        return text.count("\n", 0, match.start()) + 1
    return None


def load_user_plan_template() -> dict:
    """Create the private local plan from the public example on first launch."""
    if not os.path.exists(PLAN_TEMPLATE_PATH):
        example_path = os.path.join(base_dir(), "web", "plans.example.json")
        try:
            with open(example_path, "r", encoding="utf-8") as source:
                template = json.load(source)
        except (OSError, json.JSONDecodeError) as exc:
            raise ValueError("示例计划模板读取失败，未修改本机数据。") from exc
        template["start_date"] = core.now_beijing().date().isoformat()
        _write_json(PLAN_TEMPLATE_PATH, template)
    try:
        with open(PLAN_TEMPLATE_PATH, "r", encoding="utf-8") as source:
            text = source.read()
        template = json.loads(text)
    except (OSError, json.JSONDecodeError) as exc:
        if isinstance(exc, json.JSONDecodeError):
            raise ValueError("第 {} 行：JSON 格式错误。".format(exc.lineno)) from exc
        raise ValueError("本机 plans.json 无法读取，请修复配置后重试。") from exc
    try:
        return _validate_plan_template(template)
    except ValueError as exc:
        line = _validation_line(text, str(exc))
        if line:
            raise ValueError("第 {} 行：{}".format(line, exc)) from exc
        raise


def _configure_core_schedule(template: dict) -> None:
    first_phase = template["phases"][0]
    rounds = tuple(
        core.Round(
            key=item["key"],
            title=item["title"],
            start=item["start"],
            end=item["end"],
            task=item["task"],
            standard=item["standard"],
        )
        for item in first_phase["rounds"]
    )
    core.configure_schedule(
        rounds,
        date.fromisoformat(template["start_date"]),
        template["total_days"],
    )


def migrate_legacy_state() -> None:
    """合并旧版本可能保存的位置，统一迁移到 LOCALAPPDATA。"""
    if os.path.exists(STATE_PATH):
        return
    here = os.path.dirname(os.path.abspath(__file__))
    project_root = os.path.abspath(os.path.join(here, ".."))
    candidates = [
        os.path.join(here, "data", "state.json"),
        os.path.join(here, "data", "state.json.backup"),
        os.path.join(project_root, "data", "state.json"),
        os.path.join(project_root, "data", "state.json.backup"),
        os.path.join(here, "dist", "data", "state.json"),
        os.path.join(here, "dist", "data", "state.json.backup"),
        os.path.join(here, "list.exe", "data", "state.json"),
        os.path.join(here, "list.exe", "data", "state.json.backup"),
    ]
    executable_dir = os.path.dirname(sys.executable if getattr(sys, "frozen", False)
                                     else here)
    candidates.append(os.path.join(executable_dir, "data", "state.json"))
    candidates.append(os.path.join(executable_dir, "data", "state.json.backup"))
    existing = [path for path in candidates if os.path.exists(path)]
    if not existing:
        return
    latest = max(existing, key=os.path.getmtime)
    try:
        state = core.load_state(latest)
        core.save_state(STATE_PATH, state)
    except (OSError, ValueError):
        pass


class Api:
    """JS <-> Python 桥接。方法名即 JS 里 pywebview.api.<name>。"""

    def __init__(self) -> None:
        self._main_window = None
        self._status = {"text": core.status_text(core.now_beijing()),
                        "sub": "0/%d 轮" % len(core.DEFAULT_ROUNDS), "say": ""}
        self._lock = threading.Lock()
        self._state_lock = threading.RLock()
        self.quitting = False

    # ---- 数据 ----
    def get_state(self) -> str:
        with self._state_lock:
            return core.load_state(STATE_PATH).to_json()

    def save_state(self, text: str) -> bool:
        try:
            state = core.State.from_json(text)
            with self._state_lock:
                core.save_state(STATE_PATH, state)
            return True
        except (TypeError, ValueError, OSError):
            return False

    # ---- 状态接口（供前端读取） ----
    def set_status(self, text: str, sub: str, say: str = "") -> None:
        with self._lock:
            self._status = {"text": str(text), "sub": str(sub),
                            "say": str(say or "")}

    def get_status(self) -> dict:
        with self._lock:
            return dict(self._status)

    def get_app_version(self) -> str:
        return updater.APP_VERSION

    def get_plan_template(self) -> dict:
        template = load_user_plan_template()
        _configure_core_schedule(template)
        return template

    def import_plan_template(self, text: str) -> dict:
        try:
            try:
                parsed = json.loads(text)
            except json.JSONDecodeError as exc:
                return {"ok": False, "message": "第 {} 行：JSON 格式错误。".format(exc.lineno)}
            try:
                template = _validate_plan_template(parsed)
            except ValueError as exc:
                line = _validation_line(text, str(exc))
                raise ValueError("第 {} 行：{}".format(line or 1, exc)) from exc
            with self._state_lock:
                state = core.load_state(STATE_PATH)
                state.plans = [plan for plan in state.plans if not plan.get("importId")]
                state.plan_imports = []
                core.save_state(STATE_PATH, state)
                _write_json(PLAN_TEMPLATE_PATH, template)
            _configure_core_schedule(template)
        except (TypeError, ValueError, OSError) as exc:
            return {"ok": False, "message": str(exc) or "计划文件格式无效。"}
        return {"ok": True}

    def check_update(self) -> dict:
        return updater.check_for_update()

    def install_update(self, version: str) -> dict:
        try:
            staged, executable = updater.stage_update(version)
            updater.schedule_replacement(staged, executable)
        except updater.UpdateError as exc:
            return {"ok": False, "message": str(exc)}
        return {"ok": True, "message": "更新已下载并校验，应用即将重启。"}

    # ---- 窗口控制 ----
    def show_main(self) -> None:
        # 窗口操作放独立线程，避免 JS 桥接线程里同步调用卡住界面
        def _show():
            if self._main_window is not None:
                try:
                    self._main_window.show()
                    self._main_window.restore()
                except Exception:
                    pass
        threading.Thread(target=_show, daemon=True).start()

    def quit_app(self) -> None:
        """通过 pywebview 的窗口线程正常关闭，不强制结束进程。"""
        if self.quitting:
            return
        self.quitting = True
        if self._main_window is not None:
            self._main_window.destroy()

    # ---- 开机自启 ----
    def get_autostart(self) -> bool:
        return autostart.is_enabled()

    def set_autostart(self, enabled: bool) -> bool:
        return autostart.set_enabled(bool(enabled))


def _missing_pywebview() -> None:
    msg = ("List 需要 pywebview 才能运行。\n\n"
           "请先安装依赖（只需一次）：\n"
           "    pip install pywebview\n\n"
           "或直接双击 install-deps.bat 自动安装，\n"
           "然后再双击 run.bat 启动。")
    print(msg)
    if sys.platform.startswith("win"):
        try:
            import ctypes
            ctypes.windll.user32.MessageBoxW(0, msg, "List", 0x40)
        except Exception:
            pass


def main() -> int:
    try:
        import webview
    except ImportError:
        _missing_pywebview()
        return 1

    try:
        _configure_core_schedule(load_user_plan_template())
    except (OSError, ValueError) as exc:
        message = "List 本机计划配置无法加载：\n" + str(exc)
        print(message)
        if sys.platform.startswith("win"):
            try:
                import ctypes
                ctypes.windll.user32.MessageBoxW(0, message, "List", 0x10)
            except Exception:
                pass
        return 1
    migrate_legacy_state()
    api = Api()
    root = base_dir()
    index_html = os.path.join(root, "web", "index.html")

    api._main_window = webview.create_window(
        "List · 备考打卡", index_html, js_api=api,
        width=1180, height=860, min_size=(820, 620),
        background_color="#f7f3ea",
    )

    def on_main_closing():
        api.quitting = True
        return True

    api._main_window.events.closing += on_main_closing
    webview.start(
        gui="edgechromium" if sys.platform.startswith("win") else None,
        storage_path=tempfile.mkdtemp(prefix="List-WebView-"),
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
