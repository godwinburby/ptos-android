"""Android adapter for the existing PTOS Flask application.

The live workspace is shared with Termux at /storage/emulated/0/ptos-data.
Backups are stored beside it in /storage/emulated/0/ptos-backups.
"""
import os
import sys
import threading
import time
import tomllib
import tomli_w
from werkzeug.serving import make_server

LIVE_WORKSPACE = "/storage/emulated/0/ptos-data"
_server = None
_server_thread = None
_ptos = None
_ptos_web_app = None
_workspace = None
_backup_lock = threading.Lock()


def _startup_log(stage, status="started", started_at=None, progress_callback=None):
    """Emit a startup marker to Android logs and, when supplied, the native UI."""
    duration_ms = int((time.monotonic() - started_at) * 1000) if started_at is not None else 0
    duration = f" duration_ms={duration_ms}" if started_at is not None else ""
    print(
        f"PTOS_ANDROID_STARTUP stage={stage} status={status} "
        f"monotonic={time.monotonic():.3f}{duration}",
        flush=True,
    )
    if progress_callback is not None:
        try:
            progress_callback.onStage(stage, status, duration_ms)
        except Exception:
            # Diagnostics must never interrupt PTOS startup.
            pass


def _validate_live_workspace(data_dir):
    workspace = os.path.abspath(data_dir)
    if workspace != LIVE_WORKSPACE:
        raise RuntimeError(
            "Android live mode is restricted to /storage/emulated/0/ptos-data."
        )
    if not os.path.isdir(workspace):
        raise RuntimeError("The shared PTOS folder does not exist.")
    required = {
        "config/config.toml": os.path.isfile(os.path.join(workspace, "config", "config.toml")),
        "records/": os.path.isdir(os.path.join(workspace, "records")),
        "notes/": os.path.isdir(os.path.join(workspace, "notes")),
    }
    missing = [name for name, present in required.items() if not present]
    if missing:
        raise RuntimeError(
            "This folder does not pass PTOS workspace checks. Missing: "
            + ", ".join(missing)
            + ". No files were created or changed."
        )
    if not os.access(workspace, os.R_OK | os.W_OK):
        raise RuntimeError("Android does not have read/write access to the shared PTOS folder.")
    return workspace



def get_auth_status(data_dir):
    """Return 'enabled' only when usable HTTP Basic Auth credentials exist."""
    workspace = _validate_live_workspace(data_dir)
    config_path = os.path.join(workspace, "config", "config.toml")
    try:
        with open(config_path, "rb") as config_file:
            config = tomllib.load(config_file)
    except (OSError, tomllib.TOMLDecodeError) as error:
        raise RuntimeError("PTOS authentication settings could not be read safely.") from error

    auth = config.get("auth")
    if not isinstance(auth, dict):
        return "setup_required"
    if (
        auth.get("enabled") is True
        and isinstance(auth.get("username"), str)
        and bool(auth["username"].strip())
        and isinstance(auth.get("password"), str)
        and bool(auth["password"])
    ):
        return "enabled"
    return "setup_required"


def _enable_authentication(ptos, username, password):
    """Set credentials using PTOS's password hasher, then enable auth atomically."""
    if not isinstance(username, str) or not username.strip():
        raise ValueError("A non-empty PTOS username is required.")
    if not isinstance(password, str) or not password.strip():
        raise ValueError("A non-empty PTOS password is required.")

    # PTOS.set_auth() preserves the current enabled flag. The Android starter
    # config intentionally defaults it to false, so explicitly enable it in
    # a second AtomicWrite using PTOS's existing lock/backup/write mechanism.
    ptos.set_auth(username.strip(), password)
    with ptos.AtomicWrite(ptos.CONFIG_PATH, "config") as writer:
        config = tomllib.loads(writer.read_text())
        auth = config.get("auth")
        if not isinstance(auth, dict):
            raise RuntimeError("PTOS authentication configuration is invalid.")
        auth["enabled"] = True
        config["auth"] = auth
        tomli_w.dump(config, writer.stream)

    if get_auth_status(_workspace) != "enabled":
        raise RuntimeError("PTOS authentication could not be verified after setup.")


def configure_existing_workspace_auth(data_dir, username, password):
    """Explicitly set credentials for an existing unprotected workspace."""
    if get_auth_status(data_dir) == "enabled":
        raise RuntimeError(
            "This workspace already has authentication enabled. Existing credentials were not changed."
        )
    ptos = _load_ptos(data_dir)
    _enable_authentication(ptos, username, password)
    return {"ok": True, "auth": "enabled"}


def _load_ptos(data_dir, progress_callback=None):
    global _ptos, _workspace
    workspace = _validate_live_workspace(data_dir)
    if _ptos is not None:
        if _workspace != workspace:
            raise RuntimeError("PTOS is already loaded against a different workspace. Restart the app first.")
        return _ptos

    runtime_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ptos_runtime")
    if not os.path.isdir(runtime_dir):
        raise RuntimeError("PTOS runtime files were not packaged in this APK.")

    backup_dir = os.path.join(os.path.dirname(workspace), "ptos-backups")
    os.makedirs(backup_dir, exist_ok=True)

    # Configure all paths before importing PTOS.
    os.environ["PTOS_HOME"] = workspace
    os.environ["PTOS_BACKUP_DIR"] = backup_dir
    os.environ["PTOS_ANDROID"] = "1"
    os.environ["DESKTOP_MODE"] = "1"
    if runtime_dir not in sys.path:
        sys.path.insert(0, runtime_dir)

    started_at = time.monotonic()
    _startup_log("ptos_import", progress_callback=progress_callback)
    import ptos
    _startup_log("ptos_import", "finished", started_at, progress_callback)
    ptos.init_version = lambda: None
    # Do not initialise or seed a live workspace until it has passed validation.
    started_at = time.monotonic()
    _startup_log("ptos_init", progress_callback=progress_callback)
    ptos.init_ptos(demo=False)
    _startup_log("ptos_init", "finished", started_at, progress_callback)

    _ptos = ptos
    _workspace = workspace
    return ptos




def create_workspace(data_dir, demo=True, username=None, password=None):
    """Create a brand-new shared workspace, optionally seeded with demo data.

    Refuses to initialise any non-empty directory so existing or partial data
    can never be overwritten by first-run setup.
    """
    global _ptos, _workspace
    workspace = os.path.abspath(data_dir)
    if workspace != LIVE_WORKSPACE:
        raise RuntimeError("Android setup is restricted to /storage/emulated/0/ptos-data.")
    if _ptos is not None:
        raise RuntimeError("PTOS is already loaded. Restart the app before creating a workspace.")
    if os.path.exists(workspace):
        if not os.path.isdir(workspace):
            raise RuntimeError("The PTOS workspace path exists but is not a folder.")
        if os.listdir(workspace):
            raise RuntimeError(
                "The ptos-data folder is not empty. Setup was cancelled to protect existing data. "
                "Choose Open shared live PTOS workspace instead."
            )
    else:
        # Validate credentials before creating the workspace directory.
        if not isinstance(username, str) or not username.strip():
            raise ValueError("Create a PTOS username before setting up the workspace.")
        if not isinstance(password, str) or not password.strip():
            raise ValueError("Create a PTOS password before setting up the workspace.")
        os.makedirs(workspace, exist_ok=False)

    if not isinstance(username, str) or not username.strip():
        raise ValueError("Create a PTOS username before setting up the workspace.")
    if not isinstance(password, str) or not password.strip():
        raise ValueError("Create a PTOS password before setting up the workspace.")

    backup_dir = os.path.join(os.path.dirname(workspace), "ptos-backups")
    os.makedirs(backup_dir, exist_ok=True)
    os.makedirs(os.path.join(workspace, "notes"), exist_ok=True)

    runtime_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ptos_runtime")
    if not os.path.isdir(runtime_dir):
        raise RuntimeError("PTOS runtime files were not packaged in this APK.")
    os.environ["PTOS_HOME"] = workspace
    os.environ["PTOS_BACKUP_DIR"] = backup_dir
    os.environ["PTOS_ANDROID"] = "1"
    os.environ["DESKTOP_MODE"] = "1"
    if runtime_dir not in sys.path:
        sys.path.insert(0, runtime_dir)

    import ptos
    ptos.init_version = lambda: None
    ptos.init_ptos(demo=bool(demo))
    _ptos = ptos
    _workspace = workspace
    _enable_authentication(ptos, username, password)

    result = backup_workspace(workspace, force=True)
    if not result.get("created") or not result.get("path"):
        _ptos = None
        _workspace = None
        raise RuntimeError("Initial backup could not be confirmed. PTOS was not opened.")
    return {
        "ok": True,
        "demo": bool(demo),
        "workspace": workspace,
        "backup": result["path"],
    }

def backup_workspace(data_dir, force=True):
    """Create a full, ZIP-verified backup of the validated live workspace."""
    ptos = _load_ptos(data_dir)
    with _backup_lock:
        required_folders = ("records", "config", "templates", "journal", "todo", "notes")
        configured = set(ptos.get_backup_folders())
        missing = [
            folder for folder in required_folders
            if os.path.exists(os.path.join(_workspace, folder)) and folder not in configured
        ]
        if missing:
            raise RuntimeError(
                "Full backup stopped because PTOS backup settings exclude: "
                + ", ".join(missing)
                + ". Review the [backup] folders setting before proceeding."
            )
        if force or ptos.should_backup():
            path = ptos.backup_data(force=True)
            return {"ok": True, "created": True, "path": path, "backup_dir": ptos.BACKUP_DIR}
        return {"ok": True, "created": False, "path": None, "backup_dir": ptos.BACKUP_DIR}


def start_server(data_dir, progress_callback=None):
    global _server, _server_thread, _ptos_web_app
    if _server is not None and _server_thread is not None and _server_thread.is_alive():
        return _server.server_port

    # Discard a stale server object if serve_forever exited unexpectedly.
    if _server is not None:
        try:
            _server.server_close()
        except Exception:
            pass
        _server = None
        _server_thread = None

    # Authentication must be configured before PTOS is loaded or Flask binds
    # its loopback socket. This Android-only enforcement leaves original PTOS
    # defaults and desktop behaviour unchanged.
    if get_auth_status(data_dir) != "enabled":
        raise RuntimeError(
            "This PTOS workspace does not have working authentication enabled. "
            "Set up a username and password before opening it in PTOS Android."
        )

    started_at = time.monotonic()
    _startup_log("ptos_load", progress_callback=progress_callback)
    ptos = _load_ptos(data_dir, progress_callback)
    _startup_log("ptos_load", "finished", started_at, progress_callback)

    # Fail closed: do not open the live workspace if a required startup backup fails.
    started_at = time.monotonic()
    _startup_log("startup_backup", progress_callback=progress_callback)
    backup_workspace(data_dir, force=False)
    _startup_log("startup_backup", "finished", started_at, progress_callback)

    started_at = time.monotonic()
    _startup_log("ptos_web_import", progress_callback=progress_callback)
    import ptos_web
    _startup_log("ptos_web_import", "finished", started_at, progress_callback)
    app = ptos_web.app
    _ptos_web_app = app

    # Register the Android health route exactly once, before the first request.
    # Flask rejects route changes after it has begun serving requests. The
    # Python process may survive an Activity being closed, so start_server()
    # can be called again with the same Flask app already having served traffic.
    if "ptos_android_health" not in app.view_functions:
        def android_health():
            return {
                "ok": True,
                "service": "ptos-android",
                "workspace": _workspace,
                "ptos_home": ptos.BASE_DIR,
                "backup_dir": ptos.BACKUP_DIR,
            }

        app.add_url_rule(
            "/android/health",
            endpoint="ptos_android_health",
            view_func=android_health,
            methods=["GET"],
        )

    started_at = time.monotonic()
    _startup_log("flask_bind", progress_callback=progress_callback)
    _server = make_server("127.0.0.1", 0, app, threaded=True)
    _server_thread = threading.Thread(
        target=_server.serve_forever,
        name="ptos-android-flask",
        daemon=True,
    )
    _server_thread.start()
    _startup_log("flask_bind", "finished", started_at, progress_callback)
    return _server.server_port



def _build_native_todo_reminders(
    todos, remind_before_minutes, now=None, notify_routines=False, notify_due=False
):
    """Build Android alarms from PTOS todo objects without modifying todo files.

    Time-specific lead reminders use remind_before_minutes. Due notifications
    follow PTOS's notify_interval behaviour: date-only tasks surface when due
    today; timed tasks surface at their due time. Thresholds and routine
    notification preferences are respected.
    """
    import datetime as dt
    import hashlib
    import json

    now = now or dt.datetime.now()
    try:
        lead = max(0, min(120, int(remind_before_minutes)))
    except (TypeError, ValueError):
        lead = 0

    reminders = []
    horizon = now + dt.timedelta(days=30)

    def append_reminder(todo, due, due_time, fire_at, kind, title, due_label):
        description = str(getattr(todo, "description", "") or "PTOS task").strip()
        priority = getattr(todo, "priority", None)
        prefix = f"({priority}) " if priority else ""
        task_id = getattr(todo, "id", None)
        identity = (
            f"{kind}|{task_id or getattr(todo, 'line_no', 0)}|"
            f"{due.isoformat()}|{due_time or ''}|{description}"
        )
        stable_id = hashlib.sha256(identity.encode("utf-8")).hexdigest()[:24]
        reminders.append({
            "id": stable_id,
            "fire_at_ms": int(fire_at.timestamp() * 1000),
            "title": title,
            "body": f"{prefix}{description} ({due_label})",
            "todo_id": str(task_id) if task_id else None,
        })

    for todo in todos:
        if getattr(todo, "done", False):
            continue
        projects = getattr(todo, "projects", []) or []
        if "+routine" in projects and not notify_routines:
            continue

        due = getattr(todo, "due", None)
        due_time = getattr(todo, "due_time", None)
        if due is None:
            continue

        threshold = getattr(todo, "threshold", None)
        threshold_time = getattr(todo, "threshold_time", None)
        threshold_at = None
        if threshold is not None:
            try:
                threshold_at = dt.datetime.combine(
                    threshold,
                    dt.time.fromisoformat(str(threshold_time)) if threshold_time else dt.time.min,
                )
            except (TypeError, ValueError):
                continue

        due_at = None
        if due_time:
            try:
                due_at = dt.datetime.combine(due, dt.time.fromisoformat(str(due_time)))
            except (TypeError, ValueError):
                continue

        # The configured "due soon" reminder is independent of the due notification.
        if lead > 0 and due_at is not None and now < due_at <= horizon:
            fire_at = max(now, due_at - dt.timedelta(minutes=lead))
            append_reminder(
                todo, due, due_time, fire_at, "lead",
                "PTOS task due soon", f"due {due_time}",
            )

        if not notify_due:
            continue
        if due < now.date() or due > (now + dt.timedelta(days=30)).date():
            continue

        if due_at is None:
            if due != now.date():
                continue
            due_fire_at = max(now, threshold_at) if threshold_at else now
            if due_fire_at.date() != now.date():
                continue
            due_label = "due today"
        else:
            due_fire_at = max(now, due_at)
            if threshold_at:
                due_fire_at = max(due_fire_at, threshold_at)
            if due_fire_at > horizon:
                continue
            due_label = f"due {due_time}" if due_at > now else "due now"

        append_reminder(
            todo, due, due_time, due_fire_at, "due",
            "PTOS task due", due_label,
        )

    reminders.sort(key=lambda item: item["fire_at_ms"])
    return json.dumps(reminders)


def get_native_reminders_json(data_dir):
    """Return the next 30 days of PTOS reminders as JSON.

    This read-only adapter is called by Android's WorkManager worker. It uses
    PTOS's own loader, config and task model; it does not alter todo files.
    """
    import json

    ptos = _load_ptos(data_dir)
    import ptos_todo
    import ptos_service as svc

    todo_config = svc.get_config().get("todo", {})
    reminders_before = todo_config.get("remind_before_minutes", 0)
    notify_routines = todo_config.get("notify_routines", False)
    notify_due = bool(todo_config.get("notify_interval", 5) > 0 or todo_config.get("notify_once_on_startup"))
    todos, _ = ptos_todo.load_todos(ptos.TODO_PATH)
    reminders_json = _build_native_todo_reminders(
        todos,
        reminders_before,
        notify_routines=notify_routines,
        notify_due=notify_due,
    )
    # Keep diagnostics aggregate-only: never print task descriptions or file contents.
    try:
        reminder_count = len(json.loads(reminders_json))
    except (TypeError, ValueError):
        reminder_count = -1
    print(
        "PTOS_ANDROID_REMINDER_CALC "
        f"todo_count={len(todos)} reminder_count={reminder_count} "
        f"remind_before_minutes={reminders_before} notify_due={notify_due} "
        f"notify_routines={notify_routines}",
        flush=True,
    )
    return reminders_json

def stop_server():
    global _server, _server_thread
    server, thread = _server, _server_thread
    _server = None
    _server_thread = None
    if server is not None:
        # shutdown() waits for serve_forever to exit; call it only for a
        # thread that is actually running, otherwise close the socket directly.
        if thread is not None and thread.is_alive():
            try:
                server.shutdown()
            finally:
                server.server_close()
                thread.join(timeout=2.0)
        else:
            server.server_close()
