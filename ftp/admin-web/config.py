
import os
import re
import secrets
from pathlib import Path

import storage

BASE = Path(__file__).parent

def _find_ftp_home() -> Path:

    if os.environ.get("FTP_HOME"):
        return Path(os.environ["FTP_HOME"])
    sibling = BASE.parent / "ftp"
    return sibling if sibling.is_dir() else BASE.parent

FTP_HOME = _find_ftp_home()
ROOT = Path(os.environ.get("FTP_ROOT", FTP_HOME / "ftproot")).resolve()
AUDIT_LOG = Path(os.environ.get("FTP_AUDIT_LOG", FTP_HOME / "logs" / "audit.log"))
QUARANTINE = Path(os.environ.get("FTP_QUARANTINE", FTP_HOME / "quarantine")).resolve()

QUARANTINE_RETENTION_DAYS = max(0, int(os.environ.get("FTP_QUARANTINE_RETENTION_DAYS", "30") or 0))

STORE = storage.from_env(ROOT, QUARANTINE)

SECRET = os.environ.get("FTPADMIN_SECRET") or secrets.token_hex(32)
TRUST_PROXY = os.environ.get("FTPADMIN_TRUST_PROXY") == "1"

CLAMD = os.environ.get("FTP_CLAMD", "").strip()
FTP_HEALTH = (os.environ.get("FTP_HEALTH_HOST", "127.0.0.1"), int(os.environ.get("FTP_HEALTH_PORT", "2121")))

WEB_PERMS = {"user:manage", "role:manage", "audit:view", "scan:view", "scan:manage", "scan:restore", "scan:purge",
             "breakglass:grant"}

LOGIN_PERMS = WEB_PERMS - {"scan:view"}

SCAN_VIEW = ("scan:view", "scan:manage")

PERM_HIGH = {"breakglass:grant", "user:manage", "role:manage", "scan:manage", "scan:restore", "scan:purge", "config:manage",
             "file:manage", "file:delete", "file:overwrite"}

ROLE_COMPAT = {"system_admin": ("admin", 0), "security_auditor": ("readonly", 1)}

SOD_CONFLICTS = [{"system_admin", "security_auditor"}]

PRIVILEGED_ROLES = {"system_admin", "security_auditor"}
ROLE_LABELS = {"system_admin": "Quản trị hệ thống", "security_auditor": "Kiểm toán bảo mật",
               "file_manager": "Quản lý tệp", "employee": "Nhân viên"}

USERNAME_RE = re.compile(r"^[a-z0-9_.-]{3,32}$")
MIN_PASSWORD_LEN = 4
MAX_PASSWORD_LEN = 128
MAX_REASON_LENGTH = 500
BREAKGLASS_MAX_MINUTES = 480
BREAKGLASS_MIN_REASON = 5

STATUSES = ("PENDING", "CLEAN", "INFECTED", "QUARANTINED")
STATUS_LABELS = {"PENDING": "Chờ quét", "CLEAN": "Sạch", "INFECTED": "Nhiễm mã độc", "QUARANTINED": "Đã cách ly"}

PER_PAGE_CHOICES = (10, 20, 50, 100)
DEFAULT_PER_PAGE = 10
FALLBACK_PER_PAGE = 20

EVENT_LABELS = {
    "LOGIN": "Đăng nhập FTP", "LOGOUT": "Đăng xuất FTP", "UPLOAD": "Tải lên", "DOWNLOAD": "Tải về", "DELETE": "Xóa tệp",
    "RENAME": "Đổi tên", "MKDIR": "Tạo thư mục", "RMDIR": "Xóa thư mục", "SHARE": "Chia sẻ", "DENIED": "Bị từ chối",
    "AUTH_TLS": "Bật TLS", "MALWARE": "Phát hiện mã độc", "QUARANTINED": "Cách ly tệp", "SCAN": "Quét tệp",
    "SCAN_VIEW": "Xem kết quả quét", "AUDIT_VIEW": "Xem nhật ký", "SESSION_KILL": "Ngắt phiên FTP",
    "BREAKGLASS": "Break-glass", "BREAKGLASS_GRANT": "Cấp break-glass", "BREAKGLASS_REVOKE": "Thu hồi break-glass",
    "BREAKGLASS_USE": "Dùng break-glass", "ADMIN_LOGIN": "Đăng nhập quản trị", "ADMIN_LOGOUT": "Đăng xuất quản trị",
    "ADMIN_CREATE_USER": "Tạo tài khoản", "ADMIN_LOCK_USER": "Khóa/mở tài khoản", "ADMIN_RESET_PASSWORD": "Đặt lại mật khẩu",
    "ADMIN_GRANT_ROLE": "Gán vai trò", "ADMIN_REVOKE_ROLE": "Gỡ vai trò", "ADMIN_FILE_SYNC": "Đồng bộ kho tệp",
    "ADMIN_FILE_SCAN": "Quét lại tệp", "ADMIN_FILE_APPROVE": "Duyệt tệp", "ADMIN_FILE_QUARANTINE": "Cách ly tệp",
    "ADMIN_FILE_RESTORE": "Khôi phục tệp", "ADMIN_FILE_DELETE": "Xóa hẳn tệp",
    "ADMIN_SESSION_KILL": "Yêu cầu ngắt phiên FTP", "QUARANTINE_EXPIRED": "Tự xóa tệp cách ly hết hạn",
}
