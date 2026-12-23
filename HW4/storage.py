import os
import sqlite3
from contextlib import contextmanager
from pathlib import Path


class Database:
    def __init__(self, service):
        self.path = Path(os.environ.get("DATABASE_PATH", f"data/{service}.sqlite3"))
        self.path.parent.mkdir(parents=True, exist_ok=True)
        schema = Path(__file__).with_name(f"{service}.sql").read_text(encoding="utf-8")
        with self.session() as connection:
            connection.execute("PRAGMA journal_mode = WAL")
            connection.executescript(schema + """
                CREATE TABLE IF NOT EXISTS outbox (
                    id INTEGER PRIMARY KEY,
                    body TEXT NOT NULL
                );
            """)

    @contextmanager
    def session(self, *, write=False):
        connection = sqlite3.connect(self.path, timeout=10)
        connection.row_factory = sqlite3.Row
        try:
            if write:
                connection.execute("BEGIN IMMEDIATE")
            yield connection
            if write:
                connection.commit()
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()
