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



def test_create_workspace_requires_credentials_before_creating_directory(
    adapter, tmp_path, monkeypatch
):
    workspace = tmp_path / "ptos-data"
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    with pytest.raises(ValueError, match="username"):
        adapter.create_workspace(str(workspace), demo=False)

    assert not workspace.exists()


@pytest.mark.parametrize(
    "auth_section",
    [
        "",
        "[auth]\nenabled = false\nusername = 'person'\npassword = 'hash'\n",
        "[auth]\nenabled = true\nusername = ''\npassword = 'hash'\n",
        "[auth]\nenabled = true\nusername = 'person'\npassword = ''\n",
    ],
)
def test_auth_status_requires_enabled_flag_and_nonempty_credentials(
    adapter, tmp_path, monkeypatch, auth_section
):
    workspace = make_valid_workspace(tmp_path / "ptos-data")
    (workspace / "config" / "config.toml").write_text(auth_section, encoding="utf-8")
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    assert adapter.get_auth_status(str(workspace)) == "setup_required"


def test_auth_status_accepts_enabled_credentials(adapter, tmp_path, monkeypatch):
    workspace = make_valid_workspace(tmp_path / "ptos-data")
    (workspace / "config" / "config.toml").write_text(
        "[auth]\nenabled = true\nusername = 'person'\npassword = 'pbkdf2$hash'\n",
        encoding="utf-8",
    )
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    assert adapter.get_auth_status(str(workspace)) == "enabled"


def test_start_server_fails_closed_before_loading_unprotected_workspace(
    adapter, tmp_path, monkeypatch
):
    workspace = make_valid_workspace(tmp_path / "ptos-data")
    (workspace / "config" / "config.toml").write_text(
        "[auth]\nenabled = false\nusername = ''\npassword = ''\n",
        encoding="utf-8",
    )
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    def unexpected_load(_path):
        raise AssertionError("PTOS must not load before authentication is enabled.")

    monkeypatch.setattr(adapter, "_load_ptos", unexpected_load)

    with pytest.raises(RuntimeError, match="does not have working authentication"):
        adapter.start_server(str(workspace))



def test_existing_authenticated_workspace_credentials_are_not_replaced(
    adapter, tmp_path, monkeypatch
):
    workspace = make_valid_workspace(tmp_path / "ptos-data")
    config_path = workspace / "config" / "config.toml"
    original = (
        "[auth]\nenabled = true\nusername = 'existing-user'\n"
        "password = 'existing-password-hash'\n"
    )
    config_path.write_text(original, encoding="utf-8")
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    def unexpected_load(_path):
        raise AssertionError("Already-authenticated workspaces must not be rewritten.")

    monkeypatch.setattr(adapter, "_load_ptos", unexpected_load)

    with pytest.raises(RuntimeError, match="already has authentication enabled"):
        adapter.configure_existing_workspace_auth(
            str(workspace), "replacement-user", "replacement-password"
        )

    assert config_path.read_text(encoding="utf-8") == original


def test_auth_status_fails_closed_for_invalid_toml(adapter, tmp_path, monkeypatch):
    workspace = make_valid_workspace(tmp_path / "ptos-data")
    (workspace / "config" / "config.toml").write_text(
        "[auth\nenabled = true\n", encoding="utf-8"
    )
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))

    with pytest.raises(RuntimeError, match="could not be read safely"):
        adapter.get_auth_status(str(workspace))



def test_auth_setup_hashes_credentials_and_enables_auth_atomically(
    adapter, tmp_path, monkeypatch
):
    import io
    import tomllib

    workspace = make_valid_workspace(tmp_path / "ptos-data")
    config_path = workspace / "config" / "config.toml"
    config_path.write_text(
        "[auth]\nenabled = false\nusername = ''\npassword = ''\n",
        encoding="utf-8",
    )
    monkeypatch.setattr(adapter, "LIVE_WORKSPACE", str(workspace))
    monkeypatch.setattr(adapter, "_workspace", str(workspace))

    class FakeAtomicWrite:
        def __init__(self, path, resource):
            assert resource == "config"
            self.path = Path(path)
            self.buffer = io.BytesIO()

        def __enter__(self):
            return self

        def read_text(self):
            return self.path.read_text(encoding="utf-8")

        @property
        def stream(self):
            return self.buffer

        def __exit__(self, exc_type, exc_value, traceback):
            if exc_type is None:
                self.path.write_bytes(self.buffer.getvalue())
            return False

    class FakePTOS:
        CONFIG_PATH = str(config_path)
        AtomicWrite = FakeAtomicWrite

        @staticmethod
        def set_auth(username, password):
            import tomli_w

            config = tomllib.loads(config_path.read_text(encoding="utf-8"))
            config["auth"]["username"] = username
            config["auth"]["password"] = "pbkdf2$test-hash-of-" + password
            with config_path.open("wb") as output:
                tomli_w.dump(config, output)

    adapter._enable_authentication(FakePTOS, "new-user", "new-password")

    config = tomllib.loads(config_path.read_text(encoding="utf-8"))
    assert config["auth"]["enabled"] is True
    assert config["auth"]["username"] == "new-user"
    assert config["auth"]["password"] == "pbkdf2$test-hash-of-new-password"
    assert adapter.get_auth_status(str(workspace)) == "enabled"



def test_main_activity_handles_webview_navigation_failures():
    main_activity = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "MainActivity.kt"
    ).read_text(encoding="utf-8")

    assert "override fun onReceivedError(" in main_activity
    assert "request.isForMainFrame" in main_activity
    assert "override fun onReceivedHttpError(" in main_activity
    assert "errorResponse.statusCode < 400" in main_activity
    assert "errorResponse.statusCode == 401" in main_activity
    assert "showWebViewLoadError(" in main_activity


def test_android_http_auth_retry_guard_resets_after_successful_page_load():
    main_activity = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "MainActivity.kt"
    ).read_text(encoding="utf-8")

    page_finished = main_activity.split("override fun onPageFinished", 1)[1].split(
        "override fun", 1
    )[0]
    assert 'if (!url.startsWith("http://127.0.0.1:$port/")) return' in page_finished
    assert "authRetryUsed.clear()" in page_finished
    assert page_finished.index("authRetryUsed.clear()") < page_finished.index(
        "val requestedTodoId"
    )


def test_android_startup_error_screen_offers_retry():
    main_activity = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "MainActivity.kt"
    ).read_text(encoding="utf-8")

    assert 'text = "Retry PTOS"' in main_activity
    assert "showErrorScreen(details) { startPythonServer(workspacePath) }" in main_activity



def test_android_shows_loading_screen_before_workspace_startup():
    main_activity = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "MainActivity.kt"
    ).read_text(encoding="utf-8")

    on_create = main_activity.split("override fun onCreate", 1)[1].split(
        "private fun requestTodoNotificationPermission", 1
    )[0]
    assert 'showLoadingScreen("Checking PTOS workspace…")' in on_create
    assert "showLoadingScreen(message: String)" in main_activity
    assert "ProgressBar(this)" in main_activity
    assert "R.mipmap.ic_launcher" in main_activity
    assert "val iconSize = dp(144)" in main_activity
    assert 'text = "Your personal workspace"' in main_activity
    assert 'text = "Log it. Query it. Own it."' in main_activity
    assert "gravity = Gravity.CENTER" in main_activity
    assert "WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()" in main_activity
    assert 'text = "View startup diagnostics"' in main_activity
    assert "visibility = android.view.View.GONE" in main_activity
    assert "Hide startup diagnostics" in main_activity
    assert 'text = "Copy diagnostics"' in main_activity
    assert 'showLoadingScreen("Starting PTOS services…")' in main_activity


def test_android_startup_diagnostics_cover_native_and_python_stages():
    main_activity = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "MainActivity.kt"
    ).read_text(encoding="utf-8")
    adapter = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "python"
        / "ptos_android_server.py"
    ).read_text(encoding="utf-8")

    for stage in (
        "workspace_validation",
        "chaquopy_start",
        "workspace_auth_status",
        "flask_start_and_health_check",
        "reminder_sync",
        "webview_creation",
        "webview_page_finished",
    ):
        assert stage in main_activity
    for stage in ("ptos_import", "ptos_init", "startup_backup", "ptos_web_import", "flask_bind"):
        assert f'"{stage}"' in adapter
    assert "duration_ms=" in main_activity
    assert "duration_ms=" in adapter
    assert "StartupProgressBridge" in main_activity
    assert 'text = "Copy diagnostics"' in main_activity
    assert "startupDiagnosticsText()" in main_activity
    assert "progress_callback.onStage(stage, status, duration_ms)" in adapter
    assert "def start_server(data_dir, progress_callback=None):" in adapter



def test_startup_log_reports_progress_without_breaking_when_callback_fails(adapter, capsys):
    class Callback:
        def __init__(self):
            self.events = []

        def onStage(self, stage, status, duration_ms):
            self.events.append((stage, status, duration_ms))

    callback = Callback()
    adapter._startup_log("startup_backup", progress_callback=callback)
    adapter._startup_log("startup_backup", "finished", 0.0, callback)

    assert [event[:2] for event in callback.events] == [
        ("startup_backup", "started"),
        ("startup_backup", "finished"),
    ]
    assert all(event[2] >= 0 for event in callback.events)
    assert "PTOS_ANDROID_STARTUP stage=startup_backup" in capsys.readouterr().out

    class BrokenCallback:
        def onStage(self, stage, status, duration_ms):
            raise RuntimeError("UI was already closed")

    adapter._startup_log("still_safe", progress_callback=BrokenCallback())



def test_android_auth_rejection_and_cancel_keep_a_retry_path():
    main_activity = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "MainActivity.kt"
    ).read_text(encoding="utf-8")

    auth_callback = main_activity.split(
        "override fun onReceivedHttpAuthRequest", 1
    )[1].split("override fun onPageFinished", 1)[0]
    assert "previousAttemptRejected" in auth_callback
    assert "Those credentials were not accepted." in auth_callback
    assert "authDb.clearHttpAuthUsernamePassword()" in auth_callback
    assert "showAuthenticationCancelledScreen(view)" in auth_callback
    assert "authRetryUsed.remove(authKey)" in auth_callback

    cancelled_screen = main_activity.split(
        "private fun showAuthenticationCancelledScreen", 1
    )[1].split("private fun showWebViewLoadError", 1)[0]
    assert 'text = "Sign-in cancelled"' in cancelled_screen
    assert 'text = "Retry authentication"' in cancelled_screen
    assert "setTextColor(Color.WHITE)" in cancelled_screen
    assert "setBackgroundColor(Color.rgb(16, 18, 24))" in cancelled_screen
    assert "setContentView(root)" in cancelled_screen
    assert "val root = systemBarsRoot" in cancelled_screen
    assert "setContentView(view)" not in cancelled_screen
    assert "view.loadUrl(retryUrl)" in cancelled_screen



def test_exact_alarm_access_is_checked_after_notification_permission_response_even_if_denied():
    main_activity = (
        REPO_ROOT
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "godwinburby"
        / "ptosandroid"
        / "MainActivity.kt"
    ).read_text(encoding="utf-8")

    permission_callback = main_activity.split(
        "override fun onRequestPermissionsResult", 1
    )[1].split("override fun onResume", 1)[0]
    assert 'if (requestCode == 5201)' in permission_callback
    assert "requestExactAlarmAccessIfNeeded()" in permission_callback
    assert "grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED" not in permission_callback

    manifest = (
        REPO_ROOT / "app" / "src" / "main" / "AndroidManifest.xml"
    ).read_text(encoding="utf-8")
    assert 'android.permission.SCHEDULE_EXACT_ALARM' in manifest
