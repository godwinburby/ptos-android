"""Android adapter for the existing PTOS Flask application.

The live workspace is shared with Termux at /storage/emulated/0/ptos-data.
Backups are stored beside it in /storage/emulated/0/ptos-backups.
"""
import os
import sys
import threading
from werkzeug.serving import make_server

LIVE_WORKSPACE = "/storage/emulated/0/ptos-data"
# Keep the WebView origin stable so browser preferences (including ptos-theme)
# remain available after the Android Activity and Flask server are restarted.
ANDROID_SERVER_PORT = 8765
_server = None
_server_thread = None
_ptos = None
_ptos_web_app = None
_workspace = None
_backup_lock = threading.Lock()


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


def _load_ptos(data_dir):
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

    import ptos
    ptos.init_version = lambda: None
    # Do not initialise or seed a live workspace until it has passed validation.
    ptos.init_ptos(demo=False)

    _ptos = ptos
    _workspace = workspace
    return ptos




def create_workspace(data_dir, demo=True):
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
        os.makedirs(workspace, exist_ok=False)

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


def start_server(data_dir):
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

    ptos = _load_ptos(data_dir)

    # Fail closed: do not open the live workspace if a required startup backup fails.
    backup_workspace(data_dir, force=False)

    import ptos_web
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

    _server = make_server("127.0.0.1", ANDROID_SERVER_PORT, app, threaded=True)
    _server_thread = threading.Thread(
        target=_server.serve_forever,
        name="ptos-android-flask",
        daemon=True,
    )
    _server_thread.start()
    return _server.server_port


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
