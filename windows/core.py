# -*- coding: utf-8 -*-
"""List 独立版核心逻辑（纯函数，无 GUI 依赖，可单独测试）。"""
from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta, timezone

BEIJING = timezone(timedelta(hours=8), "Asia/Shanghai")
TOKYO = timezone(timedelta(hours=9), "Asia/Tokyo")

PLAN_START: date | None = None
PLAN_DAYS = 0
EBBINGHAUS_DAYS = (1, 3, 7, 15, 30)


@dataclass(frozen=True)
class Round:
    """一天中的一个长轮。start/end 为北京时间 'HH:MM'。"""
    key: str
    title: str
    start: str
    end: str
    task: str          # 清晰任务：章节/条目范围 + 题量
    standard: str      # 完成标准

    @property
    def minutes(self) -> int:
        return _hm(self.end) - _hm(self.start)


def _hm(s: str) -> int:
    h, m = s.split(":")
    return int(h) * 60 + int(m)


DEFAULT_ROUNDS: tuple[Round, ...] = ()

PASS_ROUNDS = 4    # 达标
GOOD_ROUNDS = 5    # 优秀
FULL_ROUNDS = 6    # 拉满


def configure_schedule(rounds: tuple[Round, ...], start: date | None,
                       days: int) -> None:
    """Load the user's private schedule without keeping it in source defaults."""
    global DEFAULT_ROUNDS, PLAN_START, PLAN_DAYS
    DEFAULT_ROUNDS = tuple(rounds)
    PLAN_START = start
    PLAN_DAYS = max(0, int(days))


def now_beijing() -> datetime:
    return datetime.now(BEIJING)


def now_tokyo() -> datetime:
    return datetime.now(TOKYO)


def plan_day_index(today: date, start: date | None = None,
                   days: int | None = None) -> int | None:
    """10 天计划的第几天（1 起）；不在计划期内返回 None。"""
    start = PLAN_START if start is None else start
    days = PLAN_DAYS if days is None else days
    if start is None or days <= 0:
        return None
    delta = (today - start).days
    if 0 <= delta < days:
        return delta + 1
    return None


def plan_progress_percent(today: date, start: date | None = None,
                          days: int | None = None) -> int:
    start = PLAN_START if start is None else start
    days = PLAN_DAYS if days is None else days
    if start is None or days <= 0:
        return 0
    idx = plan_day_index(today, start, days)
    if idx is None:
        return 100 if today > start + timedelta(days=days - 1) else 0
    return round(idx / days * 100)


def round_at(moment: datetime, rounds=None) -> Round | None:
    """moment（任意时区）落在哪个轮次里；休息/空档返回 None。"""
    rounds = DEFAULT_ROUNDS if rounds is None else rounds
    bj = moment.astimezone(BEIJING)
    cur = bj.hour * 60 + bj.minute
    for r in rounds:
        if _hm(r.start) <= cur < _hm(r.end):
            return r
    return None


def next_round(moment: datetime, rounds=None) -> tuple[Round, datetime] | None:
    """下一个轮次及其开始时刻（北京时间）；今天没有了返回 None。"""
    rounds = DEFAULT_ROUNDS if rounds is None else rounds
    bj = moment.astimezone(BEIJING)
    cur = bj.hour * 60 + bj.minute
    for r in rounds:
        if _hm(r.start) > cur:
            start_dt = datetime.combine(bj.date(), time(_hm(r.start) // 60, _hm(r.start) % 60), BEIJING)
            return r, start_dt
    return None


def round_remaining_seconds(moment: datetime, r: Round) -> int:
    bj = moment.astimezone(BEIJING)
    end_dt = datetime.combine(bj.date(), time(_hm(r.end) // 60, _hm(r.end) % 60), BEIJING)
    return max(0, int((end_dt - bj).total_seconds()))


def round_elapsed_seconds(moment: datetime, r: Round) -> int:
    bj = moment.astimezone(BEIJING)
    start_dt = datetime.combine(bj.date(), time(_hm(r.start) // 60, _hm(r.start) % 60), BEIJING)
    return max(0, int((bj - start_dt).total_seconds()))


def status_text(moment: datetime, rounds=None) -> str:
    """一行状态：进行中轮次+剩余，或距下一轮。"""
    rounds = DEFAULT_ROUNDS if rounds is None else rounds
    if not rounds:
        return "暂无固定日程"
    r = round_at(moment, rounds)
    if r is not None:
        return f"{r.title} · 还剩 {fmt_duration(round_remaining_seconds(moment, r))}"
    nxt = next_round(moment, rounds)
    if nxt is not None:
        r, start_dt = nxt
        wait = int((start_dt - moment.astimezone(BEIJING)).total_seconds())
        return f"下一轮 {r.title} {r.start} · 还有 {fmt_duration(wait)}"
    return "今日安排已结束"


def fmt_duration(seconds: int) -> str:
    seconds = max(0, int(seconds))
    h, rem = divmod(seconds, 3600)
    m, s = divmod(rem, 60)
    if h:
        return f"{h}小时{m:02d}分"
    if m:
        return f"{m}分{s:02d}秒"
    return f"{s}秒"


def fmt_clock(seconds: int) -> str:
    seconds = max(0, int(seconds))
    h, rem = divmod(seconds, 3600)
    m, s = divmod(rem, 60)
    return f"{h:02d}:{m:02d}:{s:02d}" if h else f"{m:02d}:{s:02d}"


@dataclass
class FocusTimer:
    """专注计时：mode='down' 逆时针倒计时 / mode='up' 顺时针正计时。"""
    total_seconds: int = 50 * 60
    mode: str = "down"
    _started_at: float | None = None     # monotonic 时间戳
    _accumulated: float = 0.0            # 已累计秒数（暂停时冻结）
    finished: bool = False

    def start(self, mono: float) -> None:
        if self._started_at is None and not self.finished:
            self._started_at = mono

    def pause(self, mono: float) -> None:
        if self._started_at is not None:
            self._accumulated += mono - self._started_at
            self._started_at = None

    def reset(self, total_seconds: int | None = None, mode: str | None = None) -> None:
        if total_seconds is not None:
            self.total_seconds = max(60, int(total_seconds))
        if mode in ("up", "down"):
            self.mode = mode
        self._started_at = None
        self._accumulated = 0.0
        self.finished = False

    @property
    def running(self) -> bool:
        return self._started_at is not None

    def elapsed(self, mono: float) -> float:
        e = self._accumulated
        if self._started_at is not None:
            e += mono - self._started_at
        return e

    def remaining(self, mono: float) -> float:
        return max(0.0, self.total_seconds - self.elapsed(mono))

    def display_seconds(self, mono: float) -> int:
        """表盘显示：倒计时显示剩余，正计时显示已专注。"""
        if self.mode == "down":
            return int(round(self.remaining(mono)))
        return int(self.elapsed(mono))

    def progress(self, mono: float) -> float:
        """0~1。倒计时=剩余比例（逆时针消退），正计时=完成比例（顺时针增长）。"""
        if self.total_seconds <= 0:
            return 0.0
        ratio = min(1.0, self.elapsed(mono) / self.total_seconds)
        return 1.0 - ratio if self.mode == "down" else ratio

    def tick(self, mono: float) -> bool:
        """每秒调用；刚到时返回 True（只触发一次）。"""
        if not self.finished and self.elapsed(mono) >= self.total_seconds:
            self.finished = True
            self.pause(mono)
            self._accumulated = float(self.total_seconds)
            return True
        return False


def ebbinghaus_due(study_log: dict[str, list[str]], today: date) -> list[tuple[int, str, list[str]]]:
    """study_log: {'2026-01-01': ['topic one', ...]}。
    返回 [(间隔天数, 学习日期, 内容列表), ...]，只含今天到期的。"""
    due = []
    for gap in EBBINGHAUS_DAYS:
        d = today - timedelta(days=gap)
        items = study_log.get(d.isoformat())
        if items:
            due.append((gap, d.isoformat(), list(items)))
    return due


def verdict(done_count: int) -> str:
    if done_count >= FULL_ROUNDS:
        return "6轮拉满"
    if done_count >= GOOD_ROUNDS:
        return "5轮优秀"
    if done_count >= PASS_ROUNDS:
        return "4轮达标"
    return f"还差 {PASS_ROUNDS - done_count} 轮达标"


# ---------------- 本地数据（JSON） ----------------

@dataclass
class State:
    checkins: dict[str, list[str]] = field(default_factory=dict)   # 日期 -> 已完成轮次 key
    custom_tasks: list[dict] = field(default_factory=list)          # 自定义日程
    plans: list[dict] = field(default_factory=list)                 # 日/周/月计划
    plan_imports: list[str] = field(default_factory=list)            # 已导入的计划模板标识
    study_log: dict[str, list[str]] = field(default_factory=dict)   # 艾宾浩斯来源
    slot_notes: dict = field(default_factory=dict)                  # 每轮备注（网页层）
    settings: dict = field(default_factory=lambda: {
        "focus_minutes": 50, "focus_mode": "down",
    })

    def to_json(self) -> str:
        return json.dumps(self.__dict__, ensure_ascii=False, indent=2)

    @classmethod
    def from_json(cls, text: str) -> "State":
        raw = json.loads(text)
        if not isinstance(raw, dict):
            raise ValueError("state must be a JSON object")
        st = cls()
        if isinstance(raw.get("checkins"), dict):
            st.checkins = {
                str(day): [str(key) for key in keys]
                for day, keys in raw["checkins"].items()
                if isinstance(day, str) and isinstance(keys, list)
            }
        if isinstance(raw.get("custom_tasks"), list):
            st.custom_tasks = [dict(task) for task in raw["custom_tasks"] if isinstance(task, dict)]
        if isinstance(raw.get("plans"), list):
            st.plans = [dict(plan) for plan in raw["plans"] if isinstance(plan, dict)]
        if isinstance(raw.get("plan_imports"), list):
            st.plan_imports = [str(item) for item in raw["plan_imports"] if isinstance(item, str)]
        if isinstance(raw.get("study_log"), dict):
            st.study_log = {
                str(day): [str(item) for item in items]
                for day, items in raw["study_log"].items()
                if isinstance(day, str) and isinstance(items, list)
            }
        if isinstance(raw.get("slot_notes"), dict):
            st.slot_notes = raw["slot_notes"]
        if isinstance(raw.get("settings"), dict):
            defaults = st.settings
            for key, value in raw["settings"].items():
                if key in defaults:
                    defaults[key] = value
            focus_minutes = defaults.get("focus_minutes")
            if isinstance(focus_minutes, bool) or not isinstance(focus_minutes, int):
                defaults["focus_minutes"] = 50
            else:
                defaults["focus_minutes"] = max(1, min(600, focus_minutes))
            if defaults.get("focus_mode") not in ("down", "up"):
                defaults["focus_mode"] = "down"
            st.settings = defaults
        return st


def load_state(path: str) -> State:
    candidates = (path, path + ".backup")
    for candidate in candidates:
        if os.path.exists(candidate):
            try:
                with open(candidate, encoding="utf-8") as f:
                    state = State.from_json(f.read())
                if candidate != path:
                    save_state(path, state)
                return state
            except (OSError, ValueError):
                continue
    return State()


def save_state(path: str, state: State) -> None:
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    tmp = path + ".tmp"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            f.write(state.to_json())
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)  # 原子替换，断电不丢数据
        backup = path + ".backup"
        try:
            with open(backup, "w", encoding="utf-8") as f:
                f.write(state.to_json())
        except OSError:
            pass
    except Exception:
        if os.path.exists(tmp):
            try:
                os.unlink(tmp)
            except OSError:
                pass
        raise


def due_custom_tasks(tasks: list[dict], moment: datetime) -> list[dict]:
    """到点且未提醒/未完成的自定义日程（兼容空格和 T 格式）。"""
    bj = moment.astimezone(BEIJING).replace(tzinfo=None)
    out = []
    for t in tasks:
        if t.get("done") or t.get("reminded"):
            continue
        try:
            raw_when = str(t["when"])
            if "T" in raw_when:
                raw_when = raw_when.replace("T", " ")
            when = datetime.strptime(raw_when, "%Y-%m-%d %H:%M")
        except (KeyError, ValueError):
            continue
        if when <= bj:
            out.append(t)
    return out
