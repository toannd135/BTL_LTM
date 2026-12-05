import os
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone

import psycopg


DEFAULT_DB_URL = "postgresql://localhost:5432/ftpserver"


def _db_url() -> str:
    url = (os.environ.get("FTP_DB_URL", "").strip() or DEFAULT_DB_URL).removeprefix("jdbc:")
    if not url.startswith(("postgresql://", "postgres://")):
        raise RuntimeError(f"FTP_DB_URL khong ho tro: {url!r} (chi postgresql://)")
    return url


DB_URL = _db_url()
DB_USER = os.environ.get("FTP_DB_USER") or None
DB_PASSWORD = os.environ.get("FTP_DB_PASSWORD") or None

DB_ERRORS: tuple = (psycopg.Error,)
DB_INTEGRITY_ERRORS: tuple = (psycopg.IntegrityError,)


class PgRow(tuple):

    def __new__(cls, values, column_index):
        row = super().__new__(cls, values)
        row._column_index = column_index
        return row

    def __getitem__(self, key):
        if isinstance(key, str):
            key = self._column_index[key]
        return super().__getitem__(key)

    def keys(self):
        return list(self._column_index)


def _pg_row_factory(cursor):
    column_index = {col.name: i for i, col in enumerate(cursor.description or ())}
    return lambda values: PgRow(values, column_index)


class DbConn:

    def __init__(self, raw):
        self.raw = raw

    @staticmethod
    def _to_pg(sql: str) -> str:
        return sql.replace("%", "%%").replace("?", "%s")

    def execute(self, sql: str, params=None):
        if not params:
            return self.raw.execute(sql)
        return self.raw.execute(self._to_pg(sql), tuple(params))

    def executemany(self, sql: str, rows):
        cur = self.raw.cursor()
        cur.executemany(self._to_pg(sql), rows)
        return cur


@contextmanager
def db():
    raw = psycopg.connect(DB_URL, user=DB_USER, password=DB_PASSWORD, connect_timeout=5,
                          row_factory=_pg_row_factory)
    try:
        yield DbConn(raw)
        raw.commit()
    finally:
        raw.close()



def utc_now(delta: timedelta = timedelta()) -> str:
    return (datetime.now(timezone.utc) + delta).strftime("%Y-%m-%d %H:%M:%S")


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")

