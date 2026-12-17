"""Fast safety regression tests for the Android PTOS adapter.

These tests exercise filesystem guards only. They use pytest temporary
directories and never access the real Android shared-storage paths.
"""
import importlib.util
from pathlib import Path

import pytest


REPO_ROOT = Path(__file__).resolve().parents[1]
ADAPTER_PATH = (
    REPO_ROOT
    / "app"
    / "src"
    / "main"
    / "python"
    / "ptos_android_server.py"
)


@pytest.fixture
def adapter(monkeypatch):
    spec = importlib.util.spec_from_file_location(
        "ptos_android_server_test", ADAPTER_PATH
    )
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)

    # Keep module state isolated between tests. No PTOS runtime is imported
    # unless a test explicitly reaches the successful initialisation path.
    monkeypatch.setattr(module, "_ptos", None)
    monkeypatch.setattr(module, "_workspace", None)
    return module


def make_valid_workspace(path: Path) -> Path:
    (path / "config").mkdir(parents=True)
    (path / "config" / "config.toml").write_text("[app]\n", encoding="utf-8")
    (path / "records").mkdir()
    (path / "notes").mkdir()
    return path


def test_validate_accepts_expected_workspace_structure(adapter, tmp_path, monkeypatch):
    workspace = make_valid_workspace(tmp_path / "ptos-data")
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    assert adapter._validate_live_workspace(str(workspace)) == str(workspace)


def test_validate_rejects_a_different_workspace_path(adapter, tmp_path, monkeypatch):
    expected = tmp_path / "ptos-data"
    candidate = make_valid_workspace(tmp_path / "other-data")
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(expected))

    with pytest.raises(RuntimeError, match="restricted"):
        adapter._validate_live_workspace(str(candidate))


def test_validate_rejects_a_missing_workspace(adapter, tmp_path, monkeypatch):
    workspace = tmp_path / "missing"
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    with pytest.raises(RuntimeError, match="does not exist"):
        adapter._validate_live_workspace(str(workspace))


def test_validate_rejects_incomplete_workspace(adapter, tmp_path, monkeypatch):
    workspace = tmp_path / "ptos-data"
    (workspace / "config").mkdir(parents=True)
    (workspace / "config" / "config.toml").write_text("[app]\n", encoding="utf-8")
    (workspace / "records").mkdir()
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    with pytest.raises(RuntimeError, match="Missing: notes/"):
        adapter._validate_live_workspace(str(workspace))


def test_create_workspace_refuses_to_touch_nonempty_directory(
    adapter, tmp_path, monkeypatch
):
    workspace = tmp_path / "ptos-data"
    workspace.mkdir()
    sentinel = workspace / "keep-me.txt"
    sentinel.write_text("existing user data", encoding="utf-8")
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    with pytest.raises(RuntimeError, match="not empty"):
        adapter.create_workspace(str(workspace), demo=False)

    assert sentinel.read_text(encoding="utf-8") == "existing user data"
    assert sorted(item.name for item in workspace.iterdir()) == ["keep-me.txt"]


def test_create_workspace_refuses_when_ptos_is_already_loaded(
    adapter, tmp_path, monkeypatch
):
    workspace = tmp_path / "ptos-data"
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))
    monkeypatch.setattr(adapter, "_ptos", object())

    with pytest.raises(RuntimeError, match="already loaded"):
        adapter.create_workspace(str(workspace), demo=False)

    assert not workspace.exists()
