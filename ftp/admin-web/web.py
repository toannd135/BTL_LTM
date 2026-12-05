import math
import re
from urllib.parse import urlencode, urlsplit

from fastapi import Request
from fastapi.responses import RedirectResponse
from fastapi.templating import Jinja2Templates

import config
from auditlog import audit, trim_nanos
from db import DB_ERRORS, db
from health import system_health
from rbac import role_names
from security import csrf_token
from stats import since_iso

templates = Jinja2Templates(directory=str(config.BASE / "templates"))



def fmt_bytes(n) -> str:
    n = float(n or 0)
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024:
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024
    return f"{n:.1f} TB"


def iso_utc(ts) -> str:
    ts = str(ts or "")
    if re.fullmatch(r"\d{4}-\d\d-\d\d \d\d:\d\d:\d\d", ts):
        return ts.replace(" ", "T") + "Z"
    return trim_nanos(ts)


KEY_VALUE_RE = re.compile(r"(?<!\S)([a-z_]+)=(\S+)")
KEY_LABELS = {"perms": "Quyền", "bytes": "Dung lượng", "mode": "Chế độ", "user": "Tài khoản", "scope": "Phạm vi",
              "minutes": "Phút", "reason": "Lý do", "added": "Thêm", "changed": "Đổi", "role": "Vai trò"}


def detail_parts(detail: str) -> dict:
    detail = detail or ""
    reason = ""
    if detail.startswith("reason="):
        detail, reason = "", detail.removeprefix("reason=")
    elif " reason=" in detail:
        detail, reason = detail.split(" reason=", 1)

    pairs = []
    for key, value in KEY_VALUE_RE.findall(detail):
        if key == "bytes" and value.isdigit():
            value = fmt_bytes(int(value))
        values = value.split(",") if key == "perms" else [value]
        pairs.append((KEY_LABELS.get(key, key), values))
    if reason:
        pairs.append(("Lý do", [reason]))

    text = KEY_VALUE_RE.sub("", detail).strip(" :;,")
    return {"text": text, "pairs": pairs}


templates.env.globals.update(
    fmt_bytes=fmt_bytes,
    iso_utc=iso_utc,
    event_labels=config.EVENT_LABELS,
    status_label=lambda s: config.STATUS_LABELS.get(s, s),
)
templates.env.filters.update(
    detail_parts=detail_parts,
    role_labels=lambda r: config.ROLE_LABELS.get(r, r),
    perm_risk=lambda p: "perm-high" if p in config.PERM_HIGH else "perm-low",
)



def notices(perms: set, health: dict) -> list[tuple[str, str, str]]:
    out = []
    if not health["ftp_up"]:
        out.append(("danger", f"Không kết nối được FTP server ({health['target']})", "/"))
    disk = health.get("disk")
    if disk and disk["pct"] >= 90:
        free = fmt_bytes(disk["total"] - disk["used"])
        out.append(("danger" if disk["pct"] >= 95 else "warn", f"Ổ đĩa kho tệp đã dùng {disk['pct']}% — còn {free}", "/#health"))
    try:
        with db() as c:
            if perms & set(config.SCAN_VIEW):
                counts = {r["status"]: r["n"] for r in c.execute(
                    "SELECT status, COUNT(*) n FROM files WHERE status IN ('INFECTED','PENDING') GROUP BY status")}
                if counts.get("INFECTED"):
                    out.append(("danger", f"{counts['INFECTED']} tệp nhiễm mã độc chưa xử lý", "/files?status=INFECTED"))
                if counts.get("PENDING"):
                    out.append(("warn", f"{counts['PENDING']} tệp đang chờ quét", "/files?status=PENDING"))
            if "audit:view" in perms:
                malware = c.execute("SELECT COUNT(*) FROM audit_events WHERE event='MALWARE' AND ts >= ?",
                                    (since_iso(24),)).fetchone()[0]
                if malware:
                    out.append(("danger", f"{malware} lần chặn mã độc trong 24 giờ", "/audit?event=MALWARE"))
                failed = c.execute("SELECT COUNT(*) FROM audit_events WHERE event='LOGIN' AND result='FAIL' AND ts >= ?",
                                   (since_iso(1),)).fetchone()[0]
                if failed >= 5:
                    out.append(("warn", f"{failed} lần đăng nhập FTP thất bại trong 1 giờ", "/audit?event=LOGIN&result=FAIL"))
    except DB_ERRORS:
        pass
    return out



def render(request: Request, name: str, **ctx):
    admin = request.session.get("user")
    ctx.update(csrf=csrf_token(request), admin=admin, perms=set(request.session.get("perms", [])),
               flash=request.session.pop("flash", None))
    if admin:
        ctx.setdefault("health", system_health())
        ctx["notices"] = notices(ctx["perms"], ctx["health"])
        with db() as c:
            ctx["my_roles"] = sorted(role_names(c, admin))
    return templates.TemplateResponse(request, name, ctx)


def flash(request: Request, msg: str, kind: str = "success") -> None:
    request.session["flash"] = {"msg": msg, "kind": kind}


def back(path: str) -> RedirectResponse:
    return RedirectResponse(path, status_code=303)


def refuse(request: Request, admin: str, event: str, detail: str, reason: str, msg: str, to: str = "/users"):
    audit(admin, event, f"{detail} refused reason={reason}", ok=False)
    flash(request, msg, "danger")
    return back(to)


def files_return(request: Request) -> str:
    ref = urlsplit(request.headers.get("referer", ""))
    if ref.netloc and ref.netloc != request.url.netloc:
        return "/files"
    if ref.path == "/" or ref.path.startswith("/files"):
        return ref.path + ("?" + ref.query if ref.query else "")
    return "/files"



def to_int(value, default: int) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def paginate(request: Request, total: int, page, per_page) -> dict:
    per_page = to_int(per_page, config.DEFAULT_PER_PAGE)
    if per_page not in config.PER_PAGE_CHOICES:
        per_page = config.FALLBACK_PER_PAGE
    pages = max(1, math.ceil(total / per_page))
    page = min(max(1, to_int(page, 1)), pages)

    def url(n: int, size: int = per_page) -> str:
        query = dict(request.query_params)
        query.update(page=n, per_page=size)
        return f"{request.url.path}?{urlencode(query)}"

    shown = sorted({1, pages, *range(max(1, page - 2), min(pages, page + 2) + 1)})
    links, previous = [], 0
    for n in shown:
        if n - previous > 1:
            links.append(None)
        links.append((n, url(n)))
        previous = n

    offset = (page - 1) * per_page
    return {"page": page, "pages": pages, "per_page": per_page, "total": total, "offset": offset,
            "start": offset + 1 if total else 0, "end": min(offset + per_page, total), "links": links,
            "prev": url(page - 1) if page > 1 else None, "next": url(page + 1) if page < pages else None,
            "sizes": [(s, url(1, s)) for s in config.PER_PAGE_CHOICES]}


def client_ip(conn) -> str:
    ip = conn.client.host if conn.client else "-"
    if config.TRUST_PROXY:
        forwarded = conn.headers.get("cf-connecting-ip") or conn.headers.get("x-forwarded-for", "").split(",")[0].strip()
        ip = forwarded or ip
    return ip


def sql_like(text: str) -> str:
    return re.sub(r"([\\%_])", r"\\\1", text.lower())

