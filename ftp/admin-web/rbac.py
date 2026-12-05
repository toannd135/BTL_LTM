import config
from db import db


def user_roles(c, username: str) -> list[tuple[str, str]]:
    rows = c.execute("SELECT role, scope FROM user_roles WHERE username=? ORDER BY role, scope", (username,)).fetchall()
    if rows:
        return [(r["role"], r["scope"]) for r in rows]
    user = c.execute("SELECT role FROM users WHERE username=?", (username,)).fetchone()
    if not user:
        return []
    legacy_role = "system_admin" if user["role"] == "admin" else "employee"
    return [(legacy_role, "/")]


def role_names(c, username: str) -> set[str]:
    return {role for role, _ in user_roles(c, username)}


def all_roles(c) -> list[str]:
    return [r[0] for r in c.execute("SELECT name FROM roles ORDER BY name")]


def user_perms(c, username: str) -> set[str]:
    global_roles = [role for role, scope in user_roles(c, username) if scope == "/"]
    if not global_roles:
        return set()
    placeholders = ",".join("?" * len(global_roles))
    rows = c.execute(f"SELECT permission FROM role_permissions WHERE role IN ({placeholders})", global_roles)
    return {r[0] for r in rows}


def web_perms(username: str) -> set[str]:
    with db() as c:
        user = c.execute("SELECT enabled FROM users WHERE username=?", (username,)).fetchone()
        if not user or user["enabled"] != 1:
            return set()
        perms = user_perms(c, username) & config.WEB_PERMS
    can_login = bool(perms & config.LOGIN_PERMS)
    return perms if can_login else set()


def is_sysadmin(c, username: str) -> bool:
    return ("system_admin", "/") in user_roles(c, username)


def count_other_active_admins(c, username: str) -> int:
    return c.execute(
        "SELECT COUNT(*) FROM users u WHERE u.enabled=1 AND u.username<>? AND ("
        " EXISTS(SELECT 1 FROM user_roles r WHERE r.username=u.username AND r.role='system_admin' AND r.scope='/')"
        " OR (u.role='admin' AND NOT EXISTS(SELECT 1 FROM user_roles r WHERE r.username=u.username)))",
        (username,)).fetchone()[0]


def sync_compat_role(c, username: str) -> None:
    roles = {r["role"] for r in c.execute("SELECT role FROM user_roles WHERE username=?", (username,))}
    compat_role, read_only = "user", 0
    for role in ("system_admin", "security_auditor"):
        if role in roles:
            compat_role, read_only = config.ROLE_COMPAT[role]
            break
    c.execute("UPDATE users SET role=?, read_only=? WHERE username=?", (compat_role, read_only, username))


def sod_conflict(role: str, held_roles: set[str]) -> str | None:
    for pair in config.SOD_CONFLICTS:
        if role not in pair:
            continue
        for other in pair - {role}:
            if other in held_roles:
                return other
    return None


def norm_scope(scope: str) -> str | None:
    parts = [p for p in (scope or "").strip().replace("\\", "/").split("/") if p]
    if any(p in ("..", ".") for p in parts):
        return None
    return "/" + "/".join(parts)

