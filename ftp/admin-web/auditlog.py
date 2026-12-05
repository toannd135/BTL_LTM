import contextvars
import re
from datetime import datetime, timedelta, timezone

import config
from db import DB_ERRORS, db, utc_now_iso

CLIENT_IP = contextvars.ContextVar("client_ip", default="-")

AUDIT_COLUMNS = "id, ts, session, ip, username AS user, event, result, detail"


def _one_line(text) -> str:
    return (text or "-").replace("\r", " ").replace("\n", " ").replace('"', "'")


def audit(actor: str, event: str, detail: str, ok: bool = True) -> None:
    ts = utc_now_iso()
    ip = _one_line(CLIENT_IP.get())
    actor, detail = _one_line(actor), _one_line(detail)
    result = "OK" if ok else "FAIL"
    try:
        with db() as c:
            c.execute("INSERT INTO audit_events(ts, session, ip, username, event, result, detail) VALUES (?,?,?,?,?,?,?)",
                      (ts, "web", ip, actor, event, result, detail))
    except DB_ERRORS:
        pass
    config.AUDIT_LOG.parent.mkdir(parents=True, exist_ok=True)
    with open(config.AUDIT_LOG, "a", encoding="utf-8") as f:
        f.write(f'ts={ts} session=web ip={ip} user={actor} event={event} result={result} detail="{detail}"\n')


def trim_nanos(ts: str) -> str:
    return re.sub(r"(\.\d{3})\d+", r"\1", ts or "")


def audit_row(row) -> dict:
    d = dict(row)
    d["ts"] = trim_nanos(d["ts"])
    return d


def _build_where(event="", user="", result="", ip="", session="", since="", until="") -> tuple[str, tuple]:
    conditions, args = [], []
    for column, value in (("event", event), ("username", user), ("result", result), ("ip", ip), ("session", session)):
        if value:
            conditions.append(f"{column}=?")
            args.append(value)
    if since:
        conditions.append("ts >= ?")
        args.append(since)
    if until:
        conditions.append("ts < ?")
        args.append(until)
    where = " WHERE " + " AND ".join(conditions) if conditions else ""
    return where, tuple(args)


def read_audit(limit=500, event="", user="", result="", offset=0, since_hours=0, ip="", since="", until="",
               session="") -> list[dict]:
    if since_hours:
        recent = (datetime.now(timezone.utc) - timedelta(hours=since_hours)).strftime("%Y-%m-%dT%H:%M:%S")
        since = max(since, recent)
    where, args = _build_where(event, user, result, ip, session, since, until)
    with db() as c:
        rows = c.execute(f"SELECT {AUDIT_COLUMNS} FROM audit_events{where} ORDER BY id DESC LIMIT ? OFFSET ?",
                         args + (limit, offset)).fetchall()
    return [audit_row(r) for r in rows]


def count_audit(event="", user="", result="", since="", until="", ip="", session="") -> int:
    where, args = _build_where(event, user, result, ip, session, since, until)
    with db() as c:
        return c.execute("SELECT COUNT(*) FROM audit_events" + where, args).fetchone()[0]

