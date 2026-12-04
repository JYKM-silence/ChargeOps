import json
import sqlite3
from contextlib import closing
from pathlib import Path


DEFAULT_DB = Path(__file__).resolve().parents[1] / "runs.sqlite3"

SCHEMA = """CREATE TABLE IF NOT EXISTS runs (
    seq INTEGER PRIMARY KEY,
    id TEXT NOT NULL UNIQUE,
    payload TEXT NOT NULL
)"""


def save_run(path: Path, run: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with closing(sqlite3.connect(path)) as connection, connection:
        connection.execute(SCHEMA)
        connection.execute(
            "INSERT INTO runs (id, payload) VALUES (?, ?)",
            (run["id"], json.dumps(run, ensure_ascii=False, allow_nan=False)),
        )


def load_runs(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with closing(sqlite3.connect(path)) as connection:
        table = connection.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='runs'").fetchone()
        if table is None:
            return []
        return [json.loads(payload) for payload, in connection.execute("SELECT payload FROM runs ORDER BY seq DESC")]
