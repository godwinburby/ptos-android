"""Read the configured PTOS To-do file path for Android file monitoring."""

import os

from ptos_android_server import _load_ptos


def get_native_todo_file_path(data_dir):
    """Return the active workspace's configured To-do file path.

    Use PTOS's resolved path rather than assuming a fixed todo/ directory.
    This function is read-only and does not create or modify workspace files.
    """
    ptos = _load_ptos(data_dir)
    return os.path.abspath(os.fspath(ptos.TODO_PATH))
