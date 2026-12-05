from datetime import datetime, timedelta, timezone

from db import db

ALIVE_SECONDS = 20


def _iso(t: datetime) -> str:
    return t.strftime("%Y-%m-%dT%H:%M:%S.") + f"{t.microsecond // 1000:03d}Z"


def live_sessions() -> list[dict]:
    cutoff = _iso(datetime.now(timezone.utc) - timedelta(seconds=ALIVE_SECONDS))
    with db() as c:
        rows = c.execute("SELECT id, server_id, ip, username, tls, started_at, last_seen, kill_requested "
                         "FROM ftp_sessions WHERE last_seen >= ? ORDER BY started_at DESC, id", (cutoff,)).fetchall()
    return [{"id": r["id"], "server_id": r["server_id"], "ip": r["ip"] or "-", "username": r["username"],
             "tls": bool(r["tls"]), "started_at": r["started_at"], "last_seen": r["last_seen"],
             "killing": bool(r["kill_requested"])} for r in rows]


def request_kill(session_id: str, server_id: str) -> dict | None:
    with db() as c:
        row = c.execute("SELECT ip, username FROM ftp_sessions WHERE id=? AND server_id=?",
                        (session_id, server_id)).fetchone()
        if not row:
            return None
        c.execute("UPDATE ftp_sessions SET kill_requested=1 WHERE id=? AND server_id=?", (session_id, server_id))
    return {"ip": row["ip"] or "-", "username": row["username"]}

