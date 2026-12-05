import base64
import hashlib
import hmac
import os
import secrets

from fastapi import HTTPException, Request

from rbac import web_perms

PBKDF2_ITERATIONS = 120_000


def hash_password(password: str, iterations: int = PBKDF2_ITERATIONS) -> str:
    salt = os.urandom(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, iterations, 32)
    return f"pbkdf2${iterations}${base64.b64encode(salt).decode()}${base64.b64encode(digest).decode()}"


def verify_password(password: str, stored: str) -> bool:
    try:
        _, iterations, salt, expected = stored.split("$")
        digest = hashlib.pbkdf2_hmac("sha256", password.encode(), base64.b64decode(salt), int(iterations), 32)
        return hmac.compare_digest(digest, base64.b64decode(expected))
    except (ValueError, TypeError):
        return False


DUMMY_HASH = hash_password("dummy")



def csrf_token(request: Request) -> str:
    return request.session.setdefault("csrf", secrets.token_hex(16))


def check_csrf(request: Request, token: str) -> None:
    if not hmac.compare_digest(token or "", request.session.get("csrf", "")):
        raise HTTPException(status_code=403, detail="Phiên làm việc đã hết hạn, vui lòng tải lại trang rồi thử lại")



def require(*needed: str):
    def dependency(request: Request) -> str:
        name = request.session.get("user")
        perms = web_perms(name) if name else set()
        if not perms:
            request.session.pop("user", None)
            request.session.pop("perms", None)
            raise HTTPException(status_code=303, headers={"Location": "/login"})
        request.session["perms"] = sorted(perms)
        if needed and not perms & set(needed):
            raise HTTPException(status_code=403, detail="Không đủ quyền: cần " + " hoặc ".join(needed))
        return name
    return dependency

