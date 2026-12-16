import os
import tempfile
import threading
from datetime import datetime, timezone

from flask import Flask, jsonify

app = Flask(__name__)
_server = None
_server_thread = None
_data_dir = None


@app.get("/")
def index():
    return """
    <!doctype html>
    <html lang="en">
    <head>
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <title>PTOS Android prototype</title>
      <style>
        body { font: 16px system-ui, sans-serif; max-width: 42rem; margin: 2rem auto; padding: 0 1rem; }
        button { padding: .8rem 1rem; font-size: 1rem; }
        pre { white-space: pre-wrap; background: #f2f2f2; padding: 1rem; border-radius: .5rem; }
      </style>
    </head>
    <body>
      <h1>PTOS Android prototype</h1>
      <p>This page is served by Flask running inside the Android app.</p>
      <p>It writes only a disposable test file in <code>PTOS-Android-Prototype</code>.
      Your existing PTOS data is not accessed.</p>
      <button id="write">Write test file</button>
      <pre id="result">Waiting for test...</pre>
      <script>
        document.getElementById("write").addEventListener("click", async () => {
          const result = document.getElementById("result");
          result.textContent = "Writing...";
          try {
            const response = await fetch("/api/write-test", {method: "POST"});
            const data = await response.json();
            result.textContent = JSON.stringify(data, null, 2);
          } catch (error) {
            result.textContent = String(error);
          }
        });
      </script>
    </body>
    </html>
    """


@app.post("/api/write-test")
def write_test():
    os.makedirs(_data_dir, exist_ok=True)
    target = os.path.join(_data_dir, "prototype-test.txt")
    content = (
        "PTOS Android shared-storage prototype test\n"
        f"Written: {datetime.now(timezone.utc).isoformat()}\n"
        "This file is disposable and is not part of the user's live PTOS data.\n"
    )

    fd, temporary = tempfile.mkstemp(prefix=".ptos-test-", dir=_data_dir, text=True)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(content)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, target)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)

    return jsonify({"ok": True, "file": target, "content": content})


@app.get("/health")
def health():
    return jsonify({"ok": True, "service": "ptos-android-prototype"})


def start_server(data_dir):
    global _server, _server_thread, _data_dir
    if _server is not None:
        return _server.server_port

    _data_dir = data_dir
    os.makedirs(_data_dir, exist_ok=True)

    from werkzeug.serving import make_server

    _server = make_server("127.0.0.1", 0, app, threaded=True)
    _server_thread = threading.Thread(
        target=_server.serve_forever,
        name="ptos-flask-server",
        daemon=True,
    )
    _server_thread.start()
    return _server.server_port
