"""Tests for the read-only Android todo reminder adapter."""

import datetime as dt
import importlib.util
from pathlib import Path
from types import SimpleNamespace


ROOT = Path(__file__).resolve().parents[1]
ADAPTER = ROOT / "app" / "src" / "main" / "python" / "ptos_android_server.py"


def load_adapter():
    spec = importlib.util.spec_from_file_location("ptos_android_reminders_test", ADAPTER)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def todo(description, due, due_time, **kwargs):
    values = dict(
        done=False, projects=[], due=due, due_time=due_time,
        description=description, priority=None, id=None, line_no=1,
    )
    values.update(kwargs)
    return SimpleNamespace(**values)


def test_builds_time_reminder_using_configured_lead_window():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    task = todo("Call customer", dt.date(2026, 12, 17), "10:30")

    import json
    reminders = json.loads(adapter._build_native_todo_reminders([task], 15, now=now))

    assert len(reminders) == 1
    assert reminders[0]["title"] == "PTOS task due soon"
    assert reminders[0]["body"] == "Call customer (due 10:30)"
    assert reminders[0]["fire_at_ms"] == int(dt.datetime(2026, 12, 17, 10, 15).timestamp() * 1000)


def test_includes_original_todo_id_in_native_reminder_payload():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    task = todo("Call customer", dt.date(2026, 12, 17), "10:30", id="t7c2b8")

    import json
    reminders = json.loads(adapter._build_native_todo_reminders([task], 15, now=now))

    assert len(reminders) == 1
    assert reminders[0]["todo_id"] == "t7c2b8"


def test_reminder_payload_keeps_missing_todo_id_empty():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    task = todo("Date-only task", dt.date(2026, 12, 17), None, id=None)

    import json
    reminders = json.loads(adapter._build_native_todo_reminders(
        [task], 0, now=now, notify_due=True
    ))

    assert len(reminders) == 1
    assert reminders[0]["todo_id"] is None


def test_schedules_immediately_when_lead_window_has_already_started():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 20)
    task = todo("Prepare report", dt.date(2026, 12, 17), "10:30")

    import json
    reminders = json.loads(adapter._build_native_todo_reminders([task], 15, now=now))

    assert len(reminders) == 1
    assert reminders[0]["fire_at_ms"] == int(now.timestamp() * 1000)


def test_skips_completed_untimed_past_and_distant_tasks():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    tasks = [
        todo("Done", dt.date(2026, 12, 17), "11:00", done=True),
        todo("No time", dt.date(2026, 12, 17), None, line_no=2),
        todo("Past", dt.date(2026, 12, 17), "09:00", line_no=3),
        todo("Far away", dt.date(2027, 2, 1), "11:00", line_no=4),
    ]

    import json
    reminders = json.loads(adapter._build_native_todo_reminders(tasks, 15, now=now))

    assert reminders == []


def test_respects_routine_setting_and_disabled_reminders():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    routine = todo("Daily review", dt.date(2026, 12, 17), "11:00", projects=["+routine"])

    import json
    assert json.loads(adapter._build_native_todo_reminders([routine], 15, now=now)) == []
    assert json.loads(adapter._build_native_todo_reminders(
        [routine], 15, now=now, notify_routines=True
    ))[0]["body"] == "Daily review (due 11:00)"
    assert json.loads(adapter._build_native_todo_reminders([routine], 0, now=now)) == []


def test_due_notifications_include_date_only_tasks_due_today():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    task = todo("Pay electricity bill", dt.date(2026, 12, 17), None)

    import json
    reminders = json.loads(adapter._build_native_todo_reminders(
        [task], 0, now=now, notify_due=True
    ))

    assert len(reminders) == 1
    assert reminders[0]["title"] == "PTOS task due"
    assert reminders[0]["body"] == "Pay electricity bill (due today)"
    assert reminders[0]["fire_at_ms"] == int(now.timestamp() * 1000)


def test_timed_task_gets_separate_lead_and_due_notifications():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    task = todo("Appointment", dt.date(2026, 12, 17), "10:30")

    import json
    reminders = json.loads(adapter._build_native_todo_reminders(
        [task], 15, now=now, notify_due=True
    ))

    assert len(reminders) == 2
    assert {item["title"] for item in reminders} == {"PTOS task due soon", "PTOS task due"}
    assert reminders[0]["id"] != reminders[1]["id"]


def test_due_notification_respects_future_threshold():
    adapter = load_adapter()
    now = dt.datetime(2026, 12, 17, 10, 0)
    task = todo(
        "Review document", dt.date(2026, 12, 17), None,
        threshold=dt.date(2026, 12, 17), threshold_time="11:00",
    )

    import json
    reminders = json.loads(adapter._build_native_todo_reminders(
        [task], 0, now=now, notify_due=True
    ))

    assert len(reminders) == 1
    assert reminders[0]["fire_at_ms"] == int(
        dt.datetime(2026, 12, 17, 11, 0).timestamp() * 1000
    )
