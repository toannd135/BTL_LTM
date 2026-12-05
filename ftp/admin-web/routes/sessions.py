import asyncio
import json
from urllib.parse import urlsplit

from fastapi import APIRouter, Depends, Request, WebSocket, WebSocketDisconnect

from auditlog import CLIENT_IP, audit
from live_sessions import live_sessions, request_kill
from rbac import web_perms
from security import require
from web import client_ip, render

router = APIRouter()

VIEW_PERMS = {"user:manage", "audit:view"}
KILL_PERM = "user:manage"
POLL_SECONDS = 1.0
RECHECK_PERMS_EVERY = 10
POLICY_VIOLATION = 1008


class SessionHub:

    def __init__(self):
        self.viewers: dict[WebSocket, str] = {}
        self.last_snapshot: list[dict] | None = None
        self.task: asyncio.Task | None = None

    async def join(self, ws: WebSocket, admin: str, perms: set[str]) -> None:
        self.viewers[ws] = admin
        snapshot = await asyncio.to_thread(live_sessions)
        await self._send(ws, snapshot, perms)
        if self.task is None or self.task.done():
            self.last_snapshot = snapshot
            self.task = asyncio.create_task(self._run())

    def leave(self, ws: WebSocket) -> None:
        self.viewers.pop(ws, None)

    async def _send(self, ws: WebSocket, snapshot: list[dict], perms: set[str]) -> None:
        await ws.send_json({"type": "sessions", "sessions": snapshot, "can_kill": KILL_PERM in perms})

    async def _run(self) -> None:
        rounds = 0
        while self.viewers:
            rounds += 1
            try:
                snapshot = await asyncio.to_thread(live_sessions)
            except Exception:
                snapshot = self.last_snapshot
            recheck = rounds % RECHECK_PERMS_EVERY == 0
            if snapshot != self.last_snapshot or recheck:
                for ws, admin in list(self.viewers.items()):
                    perms = await asyncio.to_thread(web_perms, admin)
                    if not perms & VIEW_PERMS:
                        self.leave(ws)
                        try:
                            await ws.close(code=POLICY_VIOLATION)
                        except Exception:
                            pass
                        continue
                    if snapshot != self.last_snapshot:
                        try:
                            await self._send(ws, snapshot, perms)
                        except Exception:
                            self.leave(ws)
                self.last_snapshot = snapshot
            await asyncio.sleep(POLL_SECONDS)
        self.last_snapshot = None


hub = SessionHub()


@router.get("/sessions")
def sessions_page(request: Request, admin: str = Depends(require(*VIEW_PERMS))):
    can_kill = KILL_PERM in set(request.session["perms"])
    return render(request, "sessions.html", sessions=live_sessions(), can_kill=can_kill)


def _same_origin(ws: WebSocket) -> bool:
    origin = ws.headers.get("origin")
    return origin is None or urlsplit(origin).netloc == ws.headers.get("host")


async def _handle_kill(ws: WebSocket, admin: str, msg: dict) -> None:
    perms = await asyncio.to_thread(web_perms, admin)
    if KILL_PERM not in perms:
        await ws.send_json({"type": "result", "ok": False, "msg": "Không đủ quyền ngắt phiên (cần user:manage)"})
        return
    session_id, server_id = str(msg.get("id", ""))[:64], str(msg.get("server_id", ""))[:64]
    target = await asyncio.to_thread(request_kill, session_id, server_id)
    if target is None:
        await ws.send_json({"type": "result", "ok": False, "msg": f"Phiên {session_id} không còn kết nối"})
        return
    who = target["username"] or "(chưa đăng nhập)"
    await asyncio.to_thread(audit, admin, "ADMIN_SESSION_KILL", f"{session_id} user={who} ip={target['ip']}")
    await ws.send_json({"type": "result", "ok": True,
                        "msg": f"Đã yêu cầu ngắt phiên {session_id} của {who}; FTP server sẽ ngắt trong vài giây"})


@router.websocket("/ws/sessions")
async def sessions_socket(ws: WebSocket):
    admin = ws.session.get("user")
    perms = await asyncio.to_thread(web_perms, admin) if admin else set()
    if not _same_origin(ws) or not perms & VIEW_PERMS:
        await ws.close(code=POLICY_VIOLATION)
        return
    CLIENT_IP.set(client_ip(ws))
    await ws.accept()
    await hub.join(ws, admin, perms)
    try:
        while True:
            try:
                msg = json.loads(await ws.receive_text())
            except ValueError:
                continue
            if isinstance(msg, dict) and msg.get("type") == "kill":
                await _handle_kill(ws, admin, msg)
    except (WebSocketDisconnect, RuntimeError):
        pass
    finally:
        hub.leave(ws)

