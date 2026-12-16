"""Android adapter for the existing PTOS Flask application."""
import os
import sys
import threading
from werkzeug.serving import make_server

_server = None
_server_thread = None
_workspace_marker = ".ptos_android_integration_test"


def _prepare_workspace(data_dir):
    data_dir = os.path.abspath(data_dir)
    os.makedirs(data_dir, exist_ok=True)
    marker = os.path.join(data_dir, _workspace_marker)
    existing = os.listdir(data_dir)
    if not existing:
        with open(marker, "w", encoding="utf-8") as handle:
            handle.write(
                "Disposable PTOS Android integration-test workspace.\n"
                "Not connected to the user's live PTOS data.\n"
            )
    elif not os.path.isfile(marker):
        raise RuntimeError(
            "The integration-test folder is not empty and has no PTOS Android "
            "marker. Refusing to use or modify it."
        )
    return data_dir


def start_server(data_dir):
    global _server, _server_thread
    if _server is not None:
        return _server.server_port

    runtime_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ptos_runtime")
    if not os.path.isdir(runtime_dir):
        raise RuntimeError("PTOS runtime files were not packaged in this APK.")

    workspace = _prepare_workspace(data_dir)

    # PTOS fixes BASE_DIR during import, so configure paths first.
    os.environ["PTOS_HOME"] = workspace
    os.environ["PTOS_BACKUP_DIR"] = os.path.join(workspace, "backups")
    os.environ["PTOS_ANDROID"] = "1"
    os.environ["DESKTOP_MODE"] = "1"  # Keep packaged application code read-only.
    if runtime_dir not in sys.path:
        sys.path.insert(0, runtime_dir)

    import ptos
    # Do not perform PTOS's GitHub version bootstrap from the packaged runtime.
    ptos.init_version = lambda: None
    ptos.init_ptos(demo=False)

    import ptos_web
    app = ptos_web.app

    @app.get("/android/health")
    def android_health():
        return {
            "ok": True,
            "service": "ptos-android",
            "workspace": workspace,
            "ptos_home": ptos.BASE_DIR,
        }

    _server = make_server("127.0.0.1", 0, app, threaded=True)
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
        server.shutdown()
        server.server_close()
    if thread is not None and thread.is_alive():
        thread.join(timeout=2.0)
