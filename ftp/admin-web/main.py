from fastapi import FastAPI, Request
from fastapi.responses import PlainTextResponse
from fastapi.staticfiles import StaticFiles
from starlette.middleware.sessions import SessionMiddleware

import config
import storage
from auditlog import CLIENT_IP
from routes import audit, auth, breakglass, dashboard, files, sessions, users
from web import client_ip

app = FastAPI(title="FTP Admin")


@app.middleware("http")
async def remember_client_ip(request: Request, call_next):
    CLIENT_IP.set(client_ip(request))
    return await call_next(request)


app.add_middleware(SessionMiddleware, secret_key=config.SECRET, https_only=False, same_site="strict", max_age=3600)
app.mount("/static", StaticFiles(directory=str(config.BASE / "static")), name="static")


@app.exception_handler(storage.StorageError)
async def storage_error(request: Request, exc: storage.StorageError):
    return PlainTextResponse(str(exc), status_code=400)


for module in (auth, dashboard, users, files, audit, breakglass, sessions):
    app.include_router(module.router)


PURGE_EVERY_SECONDS = 24 * 3600
PURGE_FIRST_DELAY_SECONDS = 600


@app.on_event("startup")
async def start_quarantine_retention():
    import asyncio
    from file_service import purge_expired_quarantine

    if config.QUARANTINE_RETENTION_DAYS <= 0:
        return

    async def loop():
        await asyncio.sleep(PURGE_FIRST_DELAY_SECONDS)
        while True:
            try:
                purged = await asyncio.to_thread(purge_expired_quarantine)
                if purged:
                    print(f"quarantine retention: da xoa {len(purged)} tep qua {config.QUARANTINE_RETENTION_DAYS} ngay")
            except Exception as e:
                print(f"quarantine retention failed: {e}")
            await asyncio.sleep(PURGE_EVERY_SECONDS)

    app.state.retention_task = asyncio.create_task(loop())

