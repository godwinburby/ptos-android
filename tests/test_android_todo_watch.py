"""Tests for Android's read-only To-do file path adapter."""

import importlib.util
from pathlib import Path
from types import SimpleNamespace


ROOT = Path(__file__).resolve().parents[1]
PYTHON_DIR = ROOT / "app" / "src" / "main" / "python"


def load_watch_adapter(monkeypatch):
    import sys

    server_spec = importlib.util.spec_from_file_location(
        "ptos_android_server_for_watch_test",
        PYTHON_DIR / "ptos_android_server.py",
    )
    server = importlib.util.module_from_spec(server_spec)
    assert server_spec.loader is not None
    sys.modules["ptos_android_server"] = server
    server_spec.loader.exec_module(server)

    watch_spec = importlib.util.spec_from_file_location(
        "ptos_android_todo_watch_test",
        PYTHON_DIR / "ptos_android_todo_watch.py",
    )
    watch = importlib.util.module_from_spec(watch_spec)
    assert watch_spec.loader is not None
    watch_spec.loader.exec_module(watch)
    return server, watch


def test_returns_ptos_configured_todo_file_path(monkeypatch, tmp_path):
    server, watch = load_watch_adapter(monkeypatch)
    configured_path = tmp_path / "custom-todo" / "todo.txt"
    server._load_ptos = lambda data_dir: SimpleNamespace(TODO_PATH=configured_path)

    assert watch.get_native_todo_file_path(str(tmp_path)) == str(configured_path.resolve())


def test_file_observer_watches_parent_directory_and_atomic_replacements():
    source = (
        ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "TodoFileObserverManager.kt"
    ).read_text(encoding="utf-8")

    assert "FileObserver.CLOSE_WRITE" in source
    assert "FileObserver.MOVED_TO" in source
    assert "FileObserver.CREATE" in source
    assert "FileObserver.DELETE" in source
    assert "parent.absolutePath" in source
    assert "ReminderWork.syncSoon(context)" in source
