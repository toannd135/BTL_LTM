# HƯỚNG DẪN ĐỌC HIỂU TOÀN BỘ SOURCE CODE FTP SERVER (DÀNH CHO BEGINNER)

Tài liệu này được viết theo hướng **"lần theo dấu vết thực thi"** (execution trace) trên toàn bộ mã nguồn của dự án FTP Server tại [src/main/java/ftpserver/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/).

Với **mọi luồng chạy**, tài liệu chỉ rõ:
1. **Đi qua File nào, Dòng code nào** (có link bấm trực tiếp tới dòng code).
2. **Gọi tới Hàm / Class nào** theo đúng thứ tự từ trên xuống dưới.
3. **Ý nghĩa của từng bước** (dữ liệu đầu vào, kiểm tra điều kiện gì, trạng thái thay đổi ra sao và tại sao phải viết như vậy).

---

## MỤC LỤC
1. [Kiến thức nền tảng: Mô hình FTP và Socket TCP](#1-kien-thuc-nen-tang-mo-hinh-ftp-va-socket-tcp)
2. [Bản đồ mã nguồn (Packages & Trách nhiệm)](#2-ban-do-ma-nguon)
3. [Giai đoạn 1: Khởi động Server (`Main.main` → `FtpServer.start`)](#3-giai-doan-1-khoi-dong-server)
4. [Giai đoạn 2: Tiếp nhận kết nối Client & Khởi tạo phiên](#4-giai-doan-2-tiep-nhan-ket-noi-client--khoi-tao-phien)
5. [Giai đoạn 3: Vòng lặp đọc lệnh, Điều phối (`dispatch`) & Cơ chế Phân quyền](#5-giai-doan-3-vong-lap-doc-lenh-dieu-phoi-dispatch--co-che-phan-quyen)
6. [Giai đoạn 4: Bảo mật kênh truyền & Xác thực (`AUTH TLS`, `PBSZ`, `PROT`, `USER`, `PASS`, `REIN`)](#6-giai-doan-4-bao-mat-kenh-truyen--xac-thuc)
7. [Giai đoạn 5: Thiết lập Kênh Dữ Liệu (`PASV`, `PORT`, `TYPE`)](#7-giai-doan-5-thiet-lap-kenh-du-lieu-pasv-port-type)
8. [Giai đoạn 6: Luồng truyền dữ liệu thực tế (`LIST`/`NLST`, `REST`+`RETR`, `STOR`/`APPE`)](#8-giai-doan-6-luong-truyen-du-lieu-thuc-te)
9. [Giai đoạn 7: Quản lý thư mục, tệp & thông tin (`PWD`, `CWD`, `CDUP`, `MKD`, `RMD`, `DELE`, `RNFR`/`RNTO`, `SIZE`, `MDTM`)](#9-giai-doan-7-quan-ly-thu-muc-tep--thong-tin)
10. [Giai đoạn 8: Tính năng mở rộng & Bảo mật (`SITE` Commands & Lệnh cơ bản)](#10-giai-doan-8-tinh-nang-mo-rong--bao-mat-site-commands)
11. [Giai đoạn 9: Đóng kết nối, Admin ngắt phiên & Dọn dẹp tài nguyên](#11-giai-doan-9-dong-ket-noi-admin-ngat-phien--don-dep-tai-nguyen)
12. [Bảng tra cứu nhanh: Tất cả lệnh FTP đi qua hàm nào, dòng nào?](#12-bang-tra-cuu-nhanh-tat-ca-lenh-ftp-di-qua-ham-nao-dong-nao)

---

<a id="1-kien-thuc-nen-tang-mo-hinh-ftp-va-socket-tcp"></a>
## 1. KIẾN THỨC NỀN TẢNG: MÔ HÌNH FTP VÀ SOCKET TCP

Trước khi đọc từng dòng code, bạn cần nắm **3 điểm cốt lõi** của giao thức FTP (RFC 959 & RFC 4217):

```
                    ┌─────────────────────────┐
                    │ Client (FileZilla / GUI)│
                    └───────────┬─────────────┘
                                │
        Kênh 1: Control Channel │ Port 21 (hoặc 2121): Gửi lệnh text & nhận mã 220, 331, 230...
        (Sống suốt cả phiên)    ▼
                    ┌─────────────────────────┐
                    │   FTP Server (Port 21)  │
                    └───────────┬─────────────┘
                                │
        Kênh 2: Data Channel    │ Port trong dải [data.port.min, data.port.max] (VD: 50000-50100)
        (Mở khi truyền, xong đóng)▼
                    ┌─────────────────────────┐
                    │ Danh sách / Nội dung tệp│
                    └─────────────────────────┘
```

1. **FTP dùng HAI kênh kết nối TCP độc lập:**
   - **Kênh Điều Khiển (Control Connection):** Client kết nối vào `control.port` (mặc định `21` hoặc `2121`). Kênh này truyền các dòng lệnh ASCII kết thúc bằng `\r\n` (`USER`, `PASS`, `LIST`, `RETR`...) và nhận mã phản hồi (`220`, `331`, `230`, `550`...). Kênh này **tồn tại suốt cả phiên**.
   - **Kênh Dữ Liệu (Data Connection):** Chỉ được mở tạm thời khi chạy lệnh truyền dữ liệu (`LIST`, `NLST`, `RETR`, `STOR`, `APPE`). Truyền xong là **đóng ngay lập tức** để báo hiệu kết thúc luồng (EOF) cho phía bên kia.
2. **Hai chế độ mở Kênh Dữ Liệu:**
   - **PASV (Passive Mode):** Server mở sẵn một `ServerSocket` ở một port rảnh (ví dụ `50005`), báo IP + Port cho Client (`227`). Khi truyền dữ liệu, Client chủ động kết nối vào port đó.
   - **PORT (Active Mode):** Client mở port trên máy mình và báo IP + Port cho Server (`PORT h1,h2,h3,h4,p1,p2`). Khi truyền dữ liệu, Server chủ động kết nối ngược về Client.
3. **Mô hình đa luồng (Multi-threading):**
   - `FtpServer` dùng `Executors.newFixedThreadPool(20)`. Luồng chính chỉ làm nhiệm vụ `accept()` kết nối mới, rồi ném mỗi `ClientSession` vào thread pool để các client không làm nghẽn nhau.

---

<a id="2-ban-do-ma-nguon"></a>
## 2. BẢN ĐỒ MÃ NGUỒN

Toàn bộ mã nguồn Java nằm trong package `ftpserver` tại [src/main/java/ftpserver/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/):

| File / Package | Vai trò trong kiến trúc |
|---|---|
| [Main.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java) | Điểm vào `main()`: nạp config, chạy DB migration, khởi tạo các service và bật `FtpServer`. |
| [config/Config.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/config/Config.java) | Đọc `ftpserver.conf` và biến môi trường `FTP_*`, kiểm tra tính hợp lệ cấu hình. |
| [db/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/db/) | [Database.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/db/Database.java) mở kết nối PostgreSQL; [Migrator.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/db/Migrator.java) chạy tuần tự các file SQL migration. |
| [auth/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/auth/) | [UserManager.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/auth/UserManager.java) xác thực user trong DB; [PasswordHasher.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/auth/PasswordHasher.java) băm/kiểm tra mật khẩu PBKDF2-HMAC-SHA256. |
| [core/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/) | Trái tim Server: [FtpServer.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/FtpServer.java), [ClientSession.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java), [CommandRegistry.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/CommandRegistry.java), [CommandRegistrations.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/CommandRegistrations.java), [SessionRegistry.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/SessionRegistry.java), [Services.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/Services.java), [SessionState.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/SessionState.java), [FtpReply.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/FtpReply.java). |
| [command/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/) | 30 lớp `*CommandHandler` xử lý 31 lệnh FTP (riêng `StorCommandHandler` xử lý cả `STOR` và `APPE`). |
| [data/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/data/) | [DataConnection.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/data/DataConnection.java) quản lý kết nối TCP/TLS cho kênh dữ liệu (`PASV`/`PORT`). |
| [fs/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/) | [FileStore.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/FileStore.java) trừu tượng hóa lưu trữ ([LocalFileStore.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/LocalFileStore.java) hoặc [S3FileStore.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/S3FileStore.java)); [PathResolver.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/PathResolver.java) chống thoát thư mục (Path Traversal). |
| [acl/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/) | [AclService.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java) và [Perm.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/Perm.java): phân quyền theo từng tệp/thư mục (`READ`, `DOWNLOAD`, `WRITE`) và chủ sở hữu (`file_owner`). |
| [rbac/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/) | [RbacService.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/RbacService.java): nạp quyền theo vai trò + scope (`user_roles`, `role_permissions`) và cấp quyền khẩn cấp (`breakglass_grants`). |
| [scan/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/) | [ScanService.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java) & [ClamdClient.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ClamdClient.java): quét mã độc bằng ClamAV (`zINSTREAM`) hoặc lệnh nội bộ, quản lý trạng thái bảng `files` và cách ly tệp nhiễm. |
| [audit/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/audit/) | [AuditLog.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/audit/AuditLog.java): ghi nhật ký kiểm toán đồng thời ra file log và bảng `audit_events`. |
| [tls/](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/tls/) | [TlsSupport.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/tls/TlsSupport.java): nạp keystore PKCS12 và bọc `Socket` thường thành `SSLSocket` (TLS 1.2/1.3). |

---

<a id="3-giai-doan-1-khoi-dong-server"></a>
## 3. GIAI ĐOẠN 1: KHỞI ĐỘNG SERVER (`Main.main` → `FtpServer.start`)

Điểm khởi đầu của toàn chương trình là hàm `Main.main(String[] args)` tại [Main.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L51-L87). Thứ tự khởi tạo được cố định để đảm bảo DB đã chạy migration xong trước khi các service đọc bảng.

### Sơ đồ luồng khởi động:
```
Main.main() [Main.java#L51-L87]
  ├── #L52-L55 : Kiểm tra "--version"
  ├── #L57-L61 : loadConfigOrExit() ──> Config.load() [Config.java#L129-L198]
  ├── #L63     : openDatabase() ──────> new Database() -> Migrator.migrate() [Migrator.java#L41-L66]
  ├── #L64     : warnDefaultPasswords() -> SeedAccounts.harden()
  ├── #L65     : new UserManager(database)
  ├── #L66     : createFileStore() ───> S3FileStore.connect() hoặc new LocalFileStore()
  ├── #L67     : createPathResolver() -> PathResolver.virtual() hoặc new PathResolver()
  ├── #L70-L71 : CommandRegistrations.registerAll(registry) [CommandRegistrations.java#L38-L82]
  ├── #L73-L75 : new TlsSupport() [TlsSupport.java#L28-L39] (nếu bật TLS)
  ├── #L76     : new AuditLog() [AuditLog.java#L46-L59]
  ├── #L78-L79 : scanService() [Main.java#L157-L164] & scan.setAuditLog(audit)
  ├── #L80-L83 : new FtpServer(..., new Services(...)) & addShutdownHook(server::stop)
  ├── #L84     : scheduleRescan() [Main.java#L128-L154] (nếu bật clamd + rescan_days > 0)
  └── #L86     : server.start() [FtpServer.java#L53-L79] -> mở ServerSocket và accept()
```

### Luồng chạy chi tiết từng dòng & ý nghĩa:

| Bước | File & Dòng code | Hàm gọi đến | Ý nghĩa & Giải thích |
|---|---|---|---|
| 1 | [Main.java#L57-L61](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L57-L61) | `loadConfigOrExit(confPath)` ([Main.java#L90-L98](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L90-L98)) → `Config.load(confPath)` ([Config.java#L129-L198](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/config/Config.java#L129-L198)) | Đọc file `ftpserver.conf` (hoặc file truyền qua `args[0]`). Các khóa nhạy cảm (`FTP_DB_URL`, `FTP_DB_PASSWORD`, `FTP_S3_SECRET_KEY`, `FTP_TLS_KEYSTORE_PASSWORD`...) được ưu tiên ghi đè từ biến môi trường (`envOr`). Nếu cấu hình sai/mâu thuẫn (ví dụ `tls.required=true` mà không có `tls.keystore`), `Config.load` ném `IllegalArgumentException` và `loadConfigOrExit` gọi `System.exit(1)`. |
| 2 | [Main.java#L63](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L63) | `openDatabase(config)` ([Main.java#L101-L108](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L101-L108)) → `new Migrator(database).migrate()` ([Migrator.java#L41-L66](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/db/Migrator.java#L41-L66)) | Kết nối PostgreSQL theo `db.url`. `Migrator` tạo bảng `schema_migrations`, đọc danh sách file SQL từ `db/migration/index.txt`. Với mỗi file chưa chạy, hàm `apply()` ([Migrator.java#L69-L94](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/db/Migrator.java#L69-L94)) chạy SQL trong transaction và lưu checksum SHA-256; nếu file đã chạy trước đó bị sửa nội dung sẽ ném `IllegalStateException` để bảo vệ toàn vẹn lược đồ DB. |
| 3 | [Main.java#L64-L65](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L64-L65) | `warnDefaultPasswords(database)` ([Main.java#L167-L180](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L167-L180)) & `new UserManager(database)` | Kiểm tra và nâng cấp mật khẩu tài khoản mẫu nếu có biến `FTP_SEED_PASSWORD` (hoặc in cảnh báo nếu vẫn dùng mật khẩu mặc định). Sau đó tạo `UserManager` để tra cứu tài khoản trong bảng `users`. |
| 4 | [Main.java#L66-L67](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L66-L67) | `createFileStore(config)` ([Main.java#L110-L115](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L110-L115)) & `createPathResolver(config)` ([Main.java#L118-L122](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L118-L122)) | Tùy thuộc `storage.type` (`s3` hay `local`), khởi tạo `S3FileStore` (kết nối SeaweedFS/S3 + bucket quarantine) hoặc `LocalFileStore` (lưu đĩa + thư mục quarantine). `PathResolver` chuẩn hóa `rootDir` (với local gọi `rootDir.toRealPath()` ở [PathResolver.java#L20-L23](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/PathResolver.java#L20-L23) để giải quyết symlink ngay từ đầu). |
| 5 | [Main.java#L70-L71](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L70-L71) | `CommandRegistrations.registerAll(registry)` ([CommandRegistrations.java#L38-L82](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/CommandRegistrations.java#L38-L82)) | Đưa toàn bộ 31 lệnh FTP vào `Map<String, CommandHandler>` trong [CommandRegistry.java#L9-L18](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/CommandRegistry.java#L9-L18): nhóm Core (`#L44-L53`), nhóm Auth/FS (`#L55-L71`), nhóm Data (`#L73-L82`, chú ý `STOR` tạo `new StorCommandHandler(false)` còn `APPE` tạo `new StorCommandHandler(true)`). |
| 6 | [Main.java#L73-L79](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L73-L79) | `new TlsSupport(...)` ([TlsSupport.java#L28-L39](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/tls/TlsSupport.java#L28-L39)), `new AuditLog(...)` ([AuditLog.java#L46-L59](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/audit/AuditLog.java#L46-L59)), `scanService(...)` ([Main.java#L157-L164](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L157-L164)) | Nếu có keystore, `TlsSupport` nạp file PKCS12 và dựng `SSLContext`. `AuditLog` mở luồng ghi nối tiếp vào `logs/audit.log` và giữ DB để ghi bảng `audit_events`. `scanService` ưu tiên `scan.clamd` (tạo `ClamdClient` timeout 120s), nếu không có mới dùng `scan.command`, rồi gắn `audit` vào `scan` để quét nền cũng ghi log khi cách ly tệp nhiễm. |
| 7 | [Main.java#L80-L86](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L80-L86) | `new FtpServer(...)`, `addShutdownHook`, `scheduleRescan(...)` ([Main.java#L128-L154](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L128-L154)), `server.start()` | Đóng gói các dịch vụ dùng chung (`AclService`, `RbacService`, `ScanService`, `FileStore`, `SessionRegistry`) vào record [Services](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/Services.java#L17). Đăng ký shutdown hook để gọi `server.stop()` khi tắt tiến trình. Nếu có `clamd` và `scan.rescan_days > 0`, đặt luồng daemon `rescan` chạy `scan.rescanDue(...)` mỗi 24h (lần đầu sau 10 phút) để quét lại các file `PENDING` hoặc file `CLEAN` đã quét quá lâu (bắt zero-day bằng chữ ký virus mới). Cuối cùng gọi `server.start()` lắng nghe kết nối. |

---

<a id="4-giai-doan-2-tiep-nhan-ket-noi-client--khoi-tao-phien"></a>
## 4. GIAI ĐOẠN 2: TIẾP NHẬN KẾT NỐI CLIENT & KHỞI TẠO PHIÊN

Luồng chạy nằm trong [FtpServer.java#L53-L79](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/FtpServer.java#L53-L79):

```java
54: pool = Executors.newFixedThreadPool(MAX_CONCURRENT_SESSIONS); // MAX_CONCURRENT_SESSIONS = 20
55: listener = new ServerSocket(config.controlPort());
56: running = true;
...
60: if (services.sessions() != null) {
61:     services.sessions().start();
62: }
64: while (running) {
66:     Socket client = listener.accept();
69:     client.setTcpNoDelay(true);
70:     ClientSession session = new ClientSession(client, registry, userManager, pathResolver, config, tls, audit, services);
71:     pool.submit(session);
78: }
```

### Luồng chạy qua các hàm & ý nghĩa:
1. **`FtpServer.start()` ([FtpServer.java#L54-L62](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/FtpServer.java#L54-L62)):**
   - Tạo `ExecutorService` gồm cố định `20` worker thread (`#L54`), mở `ServerSocket` lắng nghe ở `control.port` (`#L55`).
   - Gọi `services.sessions().start()` ([SessionRegistry.java#L56-L66](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/SessionRegistry.java#L56-L66)): dọn các bản ghi phiên cũ còn sót lại do crash (`purgeStale()` xóa dòng có `last_seen` quá 60s ở `#L77-L79`) và bật luồng daemon `session-heartbeat` chạy `heartbeat()` mỗi `5s` (`#L64`).
2. **Đón kết nối mới (`#L66-L71`):**
   - `listener.accept()` (`#L66`) block luồng chính cho tới khi HĐH hoàn tất bắt tay TCP 3 bước với 1 client và trả về `Socket client`.
   - `client.setTcpNoDelay(true)` (`#L69`): tắt thuật toán Nagle trên kênh điều khiển. Ý nghĩa: khi server gửi liên tiếp `150` rồi `226` trên kênh điều khiển, gói `226` được đẩy đi ngay lập tức thay vì chờ ACK trễ ~40ms từ client.
   - `new ClientSession(...)` ([ClientSession.java#L106-L124](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L106-L124)): sinh `sessionId` tăng dần (`S1`, `S2`... qua `COUNTER.incrementAndGet()` ở `#L109`), đặt `ioSocket = controlSocket` (`#L123`), trạng thái ban đầu là `SessionState.CONNECTED` (`#L84`).
   - `pool.submit(session)` (`#L71`): giao `session` (implement `Runnable`) cho một worker thread trong pool chạy `ClientSession.run()`. Luồng chính lập tức quay lên `#L66` để chờ client tiếp theo.

---

<a id="5-giai-doan-3-vong-lap-doc-lenh-dieu-phoi-dispatch--co-che-phan-quyen"></a>
## 5. GIAI ĐOẠN 3: VÒNG LẶP ĐỌC LỆNH, ĐIỀU PHỐI (`dispatch`) & CƠ CHẾ PHÂN QUYỀN

Khi worker thread nhận `ClientSession`, nó chạy vào `ClientSession.run()` tại [ClientSession.java#L128-L172](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L128-L172).

### 5.1. Vòng lặp đọc lệnh: `ClientSession.run()` (`ClientSession.java#L128-L172`)

```
ClientSession.run() [#L128]
  ├── #L129-L131 : sessions.register(this, remoteIp()) ──> ghi bảng ftp_sessions
  ├── #L133      : controlSocket.setSoTimeout(idleTimeoutSeconds * 1000)
  ├── #L134      : openStreams() [#L174-L177] ──> BufferedReader + PrintWriter (US_ASCII)
  ├── #L136      : reply(220, "Service ready") [#L293-L299]
  └── #L138-L166 : while (state != SessionState.CLOSED)
                     ├── #L141      : line = reader.readLine() (block chờ lệnh, timeout -> 421 & break)
                     ├── #L154-L163 : tách commandName (viết hoa) và arg
                     └── #L165      : dispatch(commandName, arg) [#L203-L247]
```

- **Đăng ký phiên & Timeout (`#L129-L134`):** Ghi nhận phiên vào `SessionRegistry` ([SessionRegistry.java#L82-L88](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/SessionRegistry.java#L82-L88)) để trang quản trị theo dõi; đặt socket timeout (`idle.timeout.seconds`, mặc định 300s); gọi `openStreams()` (`#L174-L177`) tạo `reader`/`writer` chuẩn `US_ASCII` trên `ioSocket`.
- **Chào client (`#L136`):** Gọi `reply(FtpReply.SERVICE_READY, "Service ready")` (`#L293-L299` — **điểm duy nhất** trong toàn bộ dự án ghi dòng phản hồi `<code > <message>\r\n` ra kênh điều khiển).
- **Đọc và tách lệnh (`#L138-L165`):** Đọc từng dòng từ `reader.readLine()`. Nếu hết timeout (`SocketTimeoutException` ở `#L142-L145`) thì trả `421` rồi thoát vòng lặp. Nếu client đóng kết nối (`line == null` ở `#L146-L148`) cũng thoát. Dòng hợp lệ được cắt tại dấu cách đầu tiên thành `commandName` (uppercase) và `arg`, rồi truyền vào `dispatch()`.

### 5.2. Người gác cổng: `ClientSession.dispatch()` (`ClientSession.java#L203-L247`)

Mỗi lệnh đi qua đúng **8 bước tuần tự** trong `dispatch()` trước/khi gọi handler:

1. **Log an toàn ([ClientSession.java#L204-L205](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L204-L205)):** Nếu lệnh là `PASS`, che tham số thành `****` để không lộ mật khẩu ra stdout.
2. **Lệnh chưa cài đặt (`#L207-L210`):** Nếu nằm trong `NOT_IMPLEMENTED` (`ABOR` ở `#L45`), trả `502 Command not implemented` và dừng.
3. **Tra cứu Handler (`#L211-L215`):** Gọi `registry.resolve(commandName)` ([CommandRegistry.java#L16-L18](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/CommandRegistry.java#L16-L18)). Nếu `null` (lệnh không hỗ trợ), trả `500 Command unrecognized`.
4. **Kiểm tra chính sách TLS bắt buộc (`#L216-L225`):** Khi `config.tlsRequired() == true`:
   - `#L217-L220`: Nếu chưa bật TLS (`!tlsActive`) và lệnh không thuộc `TLS_EXEMPT` (`AUTH`, `FEAT`, `REIN`, `QUIT`, `NOOP`, `SYST`, `OPTS` ở `#L47`) → trả `530 TLS required: send AUTH TLS first`.
   - `#L221-L224`: Nếu là lệnh dùng kênh dữ liệu (`DATA_COMMANDS`: `LIST`, `NLST`, `RETR`, `STOR`, `APPE` ở `#L49`) mà chưa bật mã hóa kênh dữ liệu (`!protPrivate`) → trả `534 Data channel must be protected: send PBSZ 0 and PROT P`.
5. **Dọn trạng thái tạm giữa các lệnh (`#L226-L231`):**
   - `#L226-L228`: Nếu lệnh không thuộc `REST_KEEP` (`REST`, `RETR`, `STOR`, `APPE`, `PASV`, `PORT`, `TYPE` ở `#L51`) → xóa `restartOffset = 0` (offset của `REST` chỉ sống cho lần truyền tiếp theo).
   - `#L229-L231`: Nếu lệnh không phải `RNTO` → xóa `renameFrom = null` (tránh `RNFR` cũ còn sót lại).
6. **Kiểm tra đăng nhập (`#L232-L235`):** Nếu `handler.requiresAuth()` là `true` mà `!isAuthenticated()` (`#L512-L516`, nghĩa là state chưa ở `AUTHENTICATED`/`DATA_READY`/`TRANSFERRING`) → trả `530 Not logged in`.
7. **Kiểm tra tài khoản chỉ đọc (`#L236-L240`):** Nếu `handler.requiresWrite()` là `true` mà `user.readOnly()` là `true` → trả `550 Permission denied (read-only account)` và ghi `audit("DENIED", ..., false)`.
8. **Thực thi Handler (`#L241-L246`):** Gọi `handler.handle(this, arg)` trong `try/catch (RuntimeException)` để nếu handler gặp lỗi bất ngờ thì trả `451 Internal server error` mà không làm chết phiên.

### 5.3. Chuỗi hàm kiểm tra quyền (RBAC + ACL + Break-glass)

Các command handler không tự query DB mà gọi qua các hàm kiểm tra quyền của `ClientSession`:

| Hàm trong `ClientSession` | Dòng code | Chuỗi gọi & Ý nghĩa |
|---|---|---|
| `can(real, need)` | [#L407-L414](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L407-L414) | Ánh xạ `Perm.READ` → `"file:list"`, `Perm.DOWNLOAD` → `"file:download"`, `Perm.WRITE` → `"file:upload"`, rồi ủy quyền cho `canDo(...)`. |
| `canDo(rbacPerm, real, need)` | [#L420-L437](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L420-L437) | 1. Đổi `real` thành khóa ACL chuẩn từ gốc `root.dir` qua `aclPath(real)` (`#L385`).<br>2. Nếu là ghi (`Perm.WRITE`) vào vùng chung `/` hoặc `/home` bởi nhân viên có `personalHome` (`isSharedTopLevel` `#L444-L447`), chặn trừ khi có `breakglass(key)` (`#L425-L427`).<br>3. Kiểm tra RBAC trong bộ nhớ `grants.has(rbacPerm, key)` ([RbacService.java#L51-L58](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/RbacService.java#L51-L58)) **VÀ** (hoặc user có quyền `file:manage` bỏ qua ACL, hoặc `acl.allows(user, key, need)` ([AclService.java#L162-L165](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L162-L165))) (`#L428-L431`).<br>4. Nếu là `Perm.READ` và `grants.hasDescendant(...)` (`#L433-L435`): cho phép đi qua thư mục cha để tới scope con được cấp.<br>5. Nếu vẫn trượt: gọi `breakglass(key)` (`#L498-L507`) kiểm tra bảng `breakglass_grants` trong DB qua `rbac.activeBreakglass(...)` ([RbacService.java#L172-L188](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/RbacService.java#L172-L188)), đồng thời ghi audit `BREAKGLASS_USE` ở lần dùng đầu tiên trong phiên. |
| `acl.allows(user, key, need)` | [AclService.java#L162-L165](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L162-L165) → `effective()` [#L98-L121](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L98-L121) | Tính quyền hiệu lực trên từng tệp/thư mục:<br>- Chưa có chủ sở hữu (`ownerOf == null`) hoặc user sở hữu chính tệp/thư mục cha (`ownsAncestor` `#L184-L199`): được `Perm.WRITE`.<br>- Ngược lại, lấy mức cao nhất trong `file_acl` (`bestGrant` `#L124-L146`). Nếu chưa có nhưng có quyền trên mục con bên dưới (`hasGrantBelow` `#L149-L159`), trả `Perm.READ` để duyệt tới thư mục được chia sẻ.<br>- Tài khoản `readOnly` không bao giờ vượt quá `Perm.DOWNLOAD` (`#L113-L115`). |
| `canDelete(real)` | [#L453-L459](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L453-L459) | Cho phép xóa nếu đạt `canDo("file:delete", real, Perm.WRITE)` (người quản lý) **HOẶC** là chủ sở hữu (`acl.isOwner`) và có `file:upload` (tự xóa file mình tải nhầm). |
| `canOverwrite(real)` | [#L466-L468](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L466-L468) | Cho phép ghi đè nếu có `file:overwrite` + ACL `WRITE`, hoặc là chủ sở hữu có `file:upload` (`ownsWithUpload` `#L483-L485`). |
| `canMkdir(parent)` | [#L474-L480](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L474-L480) | Cho phép tạo thư mục nếu có `file:mkdir` + ACL `WRITE`, hoặc thư mục cha thuộc sở hữu của user có `file:upload` (trừ vùng chung `/` và `/home`). |
| `canShare(real)` | [#L488-L495](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L488-L495) | Cho phép chia sẻ nếu có `file:share` và (là `file:manage` hoặc `acl.isOwner`), hoặc có `breakglass(key)`. |

---

<a id="6-giai-doan-4-bao-mat-kenh-truyen--xac-thuc"></a>
## 6. GIAI ĐOẠN 4: BẢO MẬT KÊNH TRUYỀN & XÁC THỰC

### 6.1. Luồng nâng cấp FTPS (`AUTH TLS` → `PBSZ 0` → `PROT P`)

1. **`AUTH TLS` — [AuthCommandHandler.java#L23-L44](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/AuthCommandHandler.java#L23-L44):**
   - `#L24-L28`: Kiểm tra tham số phải là `"TLS"` hoặc `"TLS-C"`, sai trả `504`.
   - `#L29-L36`: Kiểm tra server có keystore (`session.tlsAvailable()`, sai trả `502`) và TLS chưa bật (`!session.isTlsActive()`, sai trả `503`).
   - `#L37-L43`: Gọi `session.upgradeToTls()` ([ClientSession.java#L180-L191](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L180-L191)):
     - `#L181`: Gửi `234 Proceed with negotiation` trên kênh rõ (plain TCP) để client biết bắt đầu TLS handshake.
     - `#L182`: Gọi `tls.wrap(controlSocket)` ([TlsSupport.java#L45-L51](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/tls/TlsSupport.java#L45-L51)) → bọc `controlSocket` thành `SSLSocket`, chỉ bật `TLSv1.3` / `TLSv1.2`, đặt server mode (`setUseClientMode(false)`) và chạy `ssl.startHandshake()`.
     - `#L183-L190`: Đánh dấu `tlsActive = true`, gọi lại `openStreams()` (`#L186`) để `reader`/`writer` đọc ghi qua `SSLSocket`, ghi audit `AUTH_TLS` (`#L187`) và cập nhật cờ `tls=1` trong `SessionRegistry` (`#L188-L190`). Nếu bắt tay lỗi, `#L40-L43` ghi audit thất bại và đóng phiên (`SessionState.CLOSED`).
2. **`PBSZ 0` — [PbszCommandHandler.java#L19-L26](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PbszCommandHandler.java#L19-L26):**
   - `#L20-L23`: Bắt buộc đã qua `AUTH TLS` (`503` nếu chưa).
   - `#L24-L25`: Đặt `session.setPbszDone(true)` (bắt buộc theo RFC 4217 trước `PROT`) và trả `200 PBSZ=0`.
3. **`PROT P|C` — [ProtCommandHandler.java#L19-L40](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ProtCommandHandler.java#L19-L40):**
   - `#L20-L23`: Kiểm tra đã bật `AUTH TLS` và `PBSZ` chưa (`503` nếu thiếu).
   - `#L26-L29`: Nếu là `PROT P` → `session.setProtPrivate(true)`, trả `200`. Từ đây `session.dataTls()` ([ClientSession.java#L364](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L364)) trả về `tls` để mọi kênh dữ liệu sau đó đều được mã hóa.
   - `#L30-L37`: Nếu là `PROT C` → nếu `tlsRequired()` bật thì từ chối `534`, ngược lại đặt `protPrivate = false`, trả `200`.

### 6.2. Luồng đăng nhập 2 bước (`USER` → `PASS`) & `REIN`

```mermaid
sequenceDiagram
    participant C as Client
    participant CS as ClientSession
    participant UH as UserCommandHandler
    participant PH as PassCommandHandler
    participant UM as UserManager
    participant DB as PostgreSQL
    participant RB as RbacService

    C->>CS: USER alice
    CS->>UH: handle() [UserCommandHandler.java#L19-L27]
    UH->>CS: setPendingUsername("alice"), setState(WAIT_PASS)
    UH-->>C: 331 User name okay, need password

    C->>CS: PASS matkhau123
    CS->>PH: handle() [PassCommandHandler.java#L36-L47]
    PH->>UM: authenticate("alice", "matkhau123") [UserManager.java#L26-L37]
    UM->>DB: find("alice") [UserManager.java#L39-L56]
    UM->>UM: PasswordHasher.verify() [PasswordHasher.java#L58-L67]
    alt Sai mật khẩu (user == null)
        PH->>PH: loginFailed() [#L77-L88]
        PH-->>C: 530 (hoặc 421 + CLOSED nếu sai >= 3 lần)
    else Đúng mật khẩu
        PH->>PH: loginSucceeded() [#L50-L74]
        PH->>RB: rbac.load(user) [RbacService.java#L91-L123]
        PH->>CS: setUser, setGrants, setPathResolver, setPersonalHome, setCurrentDir, setState(AUTHENTICATED)
        PH-->>C: 230 User logged in, proceed (roles: ...)
    end
```

#### Chi tiết từng dòng code:
1. **`USER <tên>` — [UserCommandHandler.java#L19-L27](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/UserCommandHandler.java#L19-L27):**
   - `#L20-L23`: Rỗng thì trả `501 Missing user name`.
   - `#L24-L26`: Gọi `session.setPendingUsername(arg)`, chuyển sang `SessionState.WAIT_PASS` và trả `331`. Server **chưa** kiểm tra DB ở đây để không làm lộ tài khoản nào tồn tại.
2. **`PASS <mật-khẩu>` — [PassCommandHandler.java#L36-L47](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PassCommandHandler.java#L36-L47):**
   - `#L37-L40`: Phải đang ở `WAIT_PASS`, nếu gửi `PASS` trước `USER` trả `503 Bad sequence of commands`.
   - `#L41`: Gọi `UserManager.authenticate(pendingUsername, arg)` ([UserManager.java#L26-L37](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/auth/UserManager.java#L26-L37)):
     - `#L30-L32`: Nếu tên là `"anonymous"`, trả về ngay `User("anonymous", null, true)` (chỉ đọc).
     - `#L33`: Gọi `find(name)` (`#L39-L56`) truy vấn `SELECT username, password_hash, role, read_only, home FROM users WHERE username = ? AND enabled = 1`.
     - `#L35-L36`: Gọi `PasswordHasher.verify(password, hash)` ([PasswordHasher.java#L58-L67](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/auth/PasswordHasher.java#L58-L67)) tính PBKDF2-HMAC-SHA256 và so sánh bằng `MessageDigest.isEqual` (constant-time). **Điểm tinh tế:** nếu `user == null`, vẫn chạy `verify()` với `DUMMY_HASH` (`#L17`) để thời gian phản hồi không tiết lộ user có tồn tại hay không (chống timing attack).
3. **Nhánh thất bại: `loginFailed()` ([PassCommandHandler.java#L77-L88](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PassCommandHandler.java#L77-L88)):**
   - `#L78-L80`: Tăng `failedLoginCount` và ghi `auditAs(..., "LOGIN", ..., false)`.
   - `#L81-L87`: Nếu sai `>= 3` lần (`MAX_FAILED_LOGINS = 3`) → trả `421` và đặt `SessionState.CLOSED` (ngắt kết nối chống brute-force). Nếu chưa tới ngưỡng → trả `530` và đưa state về `CONNECTED` để nhập lại `USER`.
4. **Nhánh thành công: `loginSucceeded()` ([PassCommandHandler.java#L50-L74](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PassCommandHandler.java#L50-L74)):**
   - `#L51-L60`: Gọi `homeResolver(session, user)` (`#L162-L171`): tạo thư mục home của user nếu chưa có, đảm bảo nằm trong `root.dir` và sinh `PathResolver` con (`child(home)`) nhốt user vào trong đó. Nếu lỗi → trả `530 Home directory unavailable`.
   - `#L61-L62`: Gắn `session.setUser(user)` (cũng cập nhật username vào `SessionRegistry`), và gọi `session.rbac().load(user)` ([RbacService.java#L91-L123](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/RbacService.java#L91-L123)) đọc vai trò từ `user_roles` + `role_permissions` (nếu chưa có trong `user_roles` thì fallback `legacyRoles()` `#L144-L149`) thành đối tượng `Grants`.
   - `#L63-L66`: Cập nhật `pathResolver`, gọi `personalHome()` (`#L95-L113`): nếu user có home là `"/"`, không `readOnly`, và có quyền `file:upload` trên `/home/<user>` thì tự tạo `/home/<user>`, di chuyển thư mục kiểu cũ nếu có (`moveLegacyHome()` `#L141-L159`), ghi nhận chủ sở hữu vào `file_owner` và đặt làm thư mục xuất phát (`currentDir`). Ngược lại gọi `startDir()` (`#L120-L132`) chọn `/` hoặc scope đầu tiên user có quyền `file:list`.
   - `#L67-L73`: Ghi audit `LOGIN`, chuyển sang `SessionState.AUTHENTICATED`, reset bộ đếm sai và trả `230` kèm danh sách `roles` (để GUI client biết ẩn/hiện nút, còn quyền thực tế luôn do server kiểm tra).
5. **`REIN` — [ReinCommandHandler.java#L18-L21](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ReinCommandHandler.java#L18-L21):**
   - Gọi `session.logout()` ([ClientSession.java#L331-L352](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L331-L352)): ghi audit `LOGOUT`, đóng `dataConnection` nếu có, xóa `user`/`grants`/`currentDir`/`restartOffset`/`renameFrom`, khôi phục `pathResolver = rootResolver`, đưa state về `CONNECTED` nhưng **giữ nguyên socket và TLS** để đăng nhập tài khoản khác, cuối cùng trả `220`.

---

<a id="7-giai-doan-5-thiet-lap-kenh-du-lieu-pasv-port-type"></a>
## 7. GIAI ĐOẠN 5: THIẾT LẬP KÊNH DỮ LIỆU (`PASV`, `PORT`, `TYPE`)

Trước khi chạy `LIST`/`NLST`/`RETR`/`STOR`/`APPE`, phiên phải chuyển sang trạng thái `SessionState.DATA_READY` thông qua `PASV` hoặc `PORT`. Lúc này **chưa có kết nối TCP dữ liệu nào thực sự được truyền** — chỉ mới chuẩn bị đầu chờ.

1. **`PASV` — [PasvCommandHandler.java#L28-L53](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PasvCommandHandler.java#L28-L53):**
   - `#L29-L31`: Nếu phiên đang giữ `dataConnection` cũ từ lần `PASV` trước mà chưa dùng → gọi `close()` ngay để chống rò rỉ cổng.
   - `#L32-L36`: Tạo `new DataConnection()`, truyền `session.dataTls()` (`#L33` — khác `null` nếu đã `PROT P`), rồi gọi `dataConnection.openPassive(min, max)` ([DataConnection.java#L33-L44](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/data/DataConnection.java#L33-L44)): duyệt từng port từ `data.port.min` đến `data.port.max`, thử `new ServerSocket(port)`, mở được cổng rảnh đầu tiên thì đặt `mode = DataMode.PASSIVE` và trả về số port (hết cổng trả `425`).
   - `#L41-L42`: Lưu `dataConnection` vào session, đổi trạng thái sang `SessionState.DATA_READY`.
   - `#L44-L52`: Lấy IP (`config.pasvAddress()` nếu server đứng sau NAT/Docker, ngược lại lấy IP cục bộ của `controlSocket`), tách `port` thành 2 byte `portHigh = port / 256`, `portLow = port % 256`, trả về `227 Entering Passive Mode (h1,h2,h3,h4,p1,p2)`.
2. **`PORT h1,h2,h3,h4,p1,p2` — [PortCommandHandler.java#L31-L76](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PortCommandHandler.java#L31-L76):**
   - `#L32-L52`: Tách 6 số nguyên trong khoảng `0..255` (`501` nếu sai cú pháp).
   - `#L53-L59`: **Chống tấn công FTP Bounce:** kiểm tra `ip` client yêu cầu phải trùng khít với IP remote của `controlSocket`; khác thì từ chối `501 PORT address must match control connection`.
   - `#L60-L75`: Tính `port = p1 * 256 + p2`, đóng `dataConnection` cũ nếu có, tạo `DataConnection` mới, gắn TLS, gọi `setActiveTarget(InetAddress, port)` ([DataConnection.java#L47-L50](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/data/DataConnection.java#L47-L50)), đặt `SessionState.DATA_READY`, trả `200`.
3. **`TYPE A|I` — [TypeCommandHandler.java#L19-L29](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/TypeCommandHandler.java#L19-L29):**
   - Đặt `TransferType.ASCII` (`A`) hoặc `TransferType.BINARY` (`I`) vào session, trả `200` (kiểu khác trả `504`).

---

<a id="8-giai-doan-6-luong-truyen-du-lieu-thuc-te"></a>
## 8. GIAI ĐOẠN 6: LUỒNG TRUYỀN DỮ LIỆU THỰC TẾ

Mọi lệnh truyền dữ liệu đều gọi `session.getDataConnection().establish(10_000)` tại [DataConnection.java#L58-L79](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/data/DataConnection.java#L58-L79):
- `#L59-L61` (**PASSIVE**): `passiveSocket.setSoTimeout(10_000)` và `passiveSocket.accept()` chờ client kết nối tới.
- `#L62-L64` (**ACTIVE**): `new Socket()` và `socket.connect(activeTarget, 10_000)` nối ngược về client.
- `#L68-L77` (**TLS nếu `PROT P`**): gọi `tls.wrap(plain)` bọc socket dữ liệu thành `SSLSocket`.

### 8.1. Luồng liệt kê thư mục (`LIST` & `NLST`)

- File xử lý: [ListCommandHandler.java#L29-L52](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ListCommandHandler.java#L29-L52) (`longFormat = true`) và [NlstCommandHandler.java#L29-L52](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/NlstCommandHandler.java#L29-L52) (`longFormat = false`), dùng chung [ListingFormatter.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ListingFormatter.java).

1. **Kiểm tra `DATA_READY` (`ListCommandHandler#L30-L33`):** Chưa gọi `PASV`/`PORT` thì trả `425`.
2. **Xác định thư mục đích (`#L34-L38`):** Gọi `ListingFormatter.targetDir(session, arg)` ([ListingFormatter.java#L45-L59](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ListingFormatter.java#L45-L59)): bỏ cờ kiểu `ls` (`-la`...), phân giải đường dẫn qua `pathResolver.resolve()`, kiểm tra `store().isDirectory(dir) && session.can(dir, Perm.READ)`. Sai trả `550 Permission denied`.
3. **Báo mở kênh & thiết lập TCP (`#L39-L41`):** Trả `150 About to open data connection` trên kênh điều khiển, gọi `establish(10_000)`, chuyển state sang `SessionState.TRANSFERRING`.
4. **Đọc kho, lọc quyền & format (`#L42-L43`):** Gọi `ListingFormatter.writeListing(...)` ([ListingFormatter.java#L61-L78](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ListingFormatter.java#L61-L78)):
   - `#L63-L66`: Gọi `store.list(dir)`, lọc từng mục con qua `session.can(p, Perm.READ)` (mục nào user không có quyền `READ` sẽ bị ẩn hoàn toàn), sắp xếp theo tên.
   - `#L68-L73`: Với `LIST`, gọi `formatLongLine()` (`#L86-L92`) và `ownerName()` (`#L81-L84`) tra chủ sở hữu từ `acl().ownerOf(...)` để tạo dòng chuẩn `ls -l`; với `NLST`, chỉ ghi tên tệp. Mỗi dòng kết thúc `\r\n`.
   - `#L74-L77`: Ghi ra `dataSocket.getOutputStream()` (US-ASCII) và `flush()`.
5. **Đóng kênh dữ liệu & hoàn tất (`#L47-L51`):** Trong `finally`, đóng `dataConnection` (`#L48` để client nhận EOF), trả state về `AUTHENTICATED` (`#L49`), rồi gửi `226 Closing data connection` (`#L51`).

### 8.2. Luồng tải tệp về (`REST` + `RETR`)

```mermaid
sequenceDiagram
    participant C as Client
    participant RH as RetrCommandHandler
    participant PR as PathResolver
    participant CS as ClientSession
    participant SC as ScanService
    participant DC as DataConnection
    participant FS as FileStore

    C->>RH: RETR bao_cao.pdf
    RH->>PR: resolve(currentDir, "bao_cao.pdf") [#L66]
    RH->>CS: store.isFile() & can(READ) & can(DOWNLOAD) [#L72-L81]
    RH->>SC: blockReason(aclPath) [#L82] -> ScanService#L484-L505
    RH-->>C: 150 About to open data connection [#L93]
    RH->>DC: establish(10_000) [#L96] -> DataConnection#L58-L79
    RH->>FS: store.read(target, offset) [#L97]
    loop buffer 8192 bytes [#L100-L105]
        FS->>RH: in.read(buffer)
        RH->>DC: out.write(buffer, 0, bytesRead)
    end
    RH->>DC: dataConnection.close() [#L112]
    RH-->>C: 226 Closing data connection [#L115]
```

#### Chi tiết từng dòng trong [RetrCommandHandler.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RetrCommandHandler.java):
1. **Lệnh `REST <offset>` (nếu có trước `RETR`):** [RestCommandHandler.java#L19-L33](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RestCommandHandler.java#L19-L33) kiểm tra `offset >= 0`, lưu `session.setRestartOffset(offset)` và trả `350`.
2. **`RetrCommandHandler.handle()` (`#L32-L56`):**
   - `#L33-L36`: Kiểm tra thiếu tên tệp (`501`).
   - `#L37-L40`: Gọi `resolveDownloadable(session, arg)` (`#L63-L89`):
     - `#L66-L71`: `pathResolver.resolve()` chống path traversal (`550` + audit nếu vi phạm).
     - `#L72-L76`: Kiểm tra `store().isFile(target) && session.can(target, Perm.READ)`. Nếu không có quyền xem, cố tình báo `"File not found"` (`550`) để không làm lộ sự tồn tại của tệp.
     - `#L77-L81`: Kiểm tra `session.can(target, Perm.DOWNLOAD)` (`550` + audit nếu bị từ chối).
     - `#L82-L87`: Gọi `session.scan().blockReason(session.aclPath(target))` ([ScanService.java#L484-L505](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java#L484-L505)): chặn tải về (`550`) nếu trạng thái trong bảng `files` là `INFECTED` / `QUARANTINED`, hoặc đang `PENDING` khi `scan.enforce=true`.
   - `#L41-L44`: Kiểm tra state phải là `DATA_READY` (`425` nếu chưa `PASV`/`PORT`).
   - `#L45-L54`: Gọi `session.consumeRestartOffset()` lấy và xóa `restartOffset`; nếu `offset > store.size(target)` thì trả `550 Invalid restart offset`.
3. **`sendFile(session, target, offset)` (`#L92-L117`):**
   - `#L93`: Trả `150 About to open data connection`.
   - `#L96-L99`: `establish(10_000)` mở `dataSocket`, `store.read(target, offset)` mở stream từ vị trí `offset` (ở `LocalFileStore#L76-L85` gọi `in.skipNBytes(offset)`), chuyển state sang `TRANSFERRING`.
   - `#L100-L106`: Đọc từng khối `8192` bytes (`BUFFER_SIZE`) và ghi thẳng ra `dataSocket` cho tới EOF (`-1`), giúp truyền file hàng GB mà chỉ tốn **8 KB RAM**.
   - `#L111-L114`: Khối `finally` luôn đóng `dataConnection` và đưa state về `AUTHENTICATED`.
   - `#L115-L116`: Trả `226 Closing data connection` và ghi audit `DOWNLOAD` kèm số byte đã gửi (và `mode=resume@offset` nếu dùng `REST`).

### 8.3. Luồng tải tệp lên (`STOR` & `APPE`) kèm Pre-scan ClamAV

File xử lý: [StorCommandHandler.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/StorCommandHandler.java) (`append=false` cho `STOR`, `append=true` cho `APPE`).

```mermaid
sequenceDiagram
    participant C as Client
    participant SH as StorCommandHandler
    participant FS as FileStore (Local/S3)
    participant SC as ScanService
    participant AV as ClamdClient (3310)
    participant DB as PostgreSQL

    C->>SH: STOR tailieu.pdf
    SH->>SH: checkWriteAccess() [#L91-L110]
    SH-->>C: 150 About to open data connection [#L118]
    SH->>FS: beginUpload(target, append, offset, sessionId) [#L126]
    Note over FS: Upload thường ghi vào tệp tạm .part-<session>
    loop đọc 8192 bytes, kiểm tra scanMaxBytes [#L131-L138]
        C->>SH: bytes qua dataSocket
        SH->>FS: out.write(buffer)
    end
    SH->>SH: dataConnection.close() [#L145]
    alt Vượt scan.max_bytes
        SH->>FS: upload.abort() [#L152]
        SH-->>C: 552 File exceeds maximum upload size
    else Lỗi truyền / đứt mạng
        SH->>SH: finishInterrupted() [#L203-L213]
        SH-->>C: 426 Transfer aborted
    else Truyền đủ & Upload thường & có clamd
        SH->>SC: prescan(upload.reopen()) [#L170, #L216-L222]
        SC->>AV: zINSTREAM [ClamdClient.java#L56-L83]
        alt INFECTED
            SH->>FS: upload.abort() [#L172] (tệp cũ còn nguyên!)
            SH->>SC: recordRejected() [#L173]
            SH-->>C: 550 WARNING: malware detected... upload rejected
        else CLEAN hoặc không prescan
            SH->>FS: upload.commit() [#L180] (ATOMIC_MOVE)
            SH->>SH: scanAfterCommit() [#L187, #L229-L236]
            SH->>DB: acl.recordOwner() nếu file mới [#L193-L196]
            SH-->>C: 226 Closing data connection [#L197]
        end
    end
```

#### Chi tiết từng dòng code trong [StorCommandHandler.java](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/StorCommandHandler.java):
1. **Kiểm tra đầu vào & Quyền (`handle()` `#L47-L83`):**
   - `#L49-L60`: Kiểm tra tham số (`501`) và `pathResolver.resolve()` (`553 Invalid file name` nếu path traversal).
   - `#L61-L65`: Xác định `isNew = !store.exists(target)` rồi gọi `checkWriteAccess()` (`#L91-L110`):
     - `#L93-L97`: Nếu tệp **đã tồn tại** (`!isNew`, bao gồm ghi đè `STOR`, nối thêm `APPE`, ghi tiếp `REST`) → phải qua `session.canOverwrite(target)` (`550` nếu không có `file:overwrite` hoặc không phải chủ sở hữu).
     - `#L98-L103`: Nếu là **tệp mới** (`isNew`) → kiểm tra quyền `Perm.WRITE` trên thư mục cha `target.getParent()`.
     - `#L104-L108`: Với tệp mới, thư mục cha bắt buộc phải đang tồn tại (`store.isDirectory(target.getParent())`).
   - `#L66-L81`: Kiểm tra `DATA_READY` (`425`), lấy `offset = consumeRestartOffset()`, từ chối nếu đích là thư mục (`#L71-L74`) hoặc `offset` lớn hơn kích thước tệp hiện có (`#L75-L81`).
2. **Nhận dữ liệu & Spooling (`receiveAndStore()` `#L116-L200`):**
   - `#L117-L128`: `direct = append || offset > 0`. Gửi `150`, mở `dataSocket` (`establish`), gọi `store.beginUpload(target, append, offset, session.sessionId())` ([LocalFileStore.java#L88-L131](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/LocalFileStore.java#L88-L131) tạo file tạm `.part-<sessionId>` nếu là upload thường, hoặc mở file đích nếu `APPE`/`REST`).
   - `#L129-L139`: Vòng lặp đọc `8192` bytes. Nếu `scanMaxBytes() > 0` (chỉ bật khi `scan.enforce=true`) và `received > maxBytes` → đánh dấu `tooLarge = true` và `break` để ngắt nhận.
   - `#L144-L147`: `finally` đóng `dataConnection` và đưa state về `AUTHENTICATED`.
   - `#L150-L157`: Nếu `tooLarge` → `upload.abort()` (xóa file tạm), trả `552`, ghi audit.
   - `#L158-L165`: Nếu lỗi I/O (`!transferOk`) → `finishInterrupted()` (`#L203-L213`: nếu là `APPE`/`REST` thì `commit` giữ phần đã nhận để lần sau nối tiếp; nếu `STOR` thường thì `abort()` xóa file tạm tránh file hỏng), trả `426`.
3. **Quét mã độc trước khi Commit (`#L167-L178`):**
   - Khi upload thường (`!direct`) và `scan().canPrescan()` (có cấu hình `clamd`): gọi `prescan(session, upload)` (`#L216-L222`) → `upload.reopen()` đọc lại file tạm (chưa đưa vào cây thư mục thật) đẩy qua `ScanService.prescan()` ([ScanService.java#L235-L241](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java#L235-L241)) → `ClamdClient.scan()` ([ClamdClient.java#L56-L83](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ClamdClient.java#L56-L83)) gửi giao thức `zINSTREAM\0` theo từng chunk 64KB.
   - Nếu `Verdict.INFECTED`: gọi `upload.abort()` (`#L172` — **tệp nhiễm không bao giờ xuất hiện trong kho và tệp cũ nếu ghi đè vẫn còn nguyên vẹn**), gọi `scan.recordRejected()` (`#L173`), trả `550 WARNING: malware detected...` và ghi audit `MALWARE`.
4. **Commit, Quét sau Commit & Ghi chủ sở hữu (`#L179-L199`):**
   - `#L179-L186`: Gọi `upload.commit()` (ở `LocalFileStore#L114` là `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`). Lỗi thì `abort()` và trả `451`.
   - `#L187-L192`: Gọi `scanAfterCommit()` (`#L229-L236`):
     - Nếu `prescanResult` đã `CLEAN` → gọi `scan.recordPrescanned()` ([ScanService.java#L244-L252](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java#L244-L252)) lưu SHA-256 + trạng thái `CLEAN` vào bảng `files` mà không cần quét lại.
     - Ngược lại (ví dụ `APPE`/`REST` hoặc prescan lỗi) → gọi `scan.scanUploadNow()` ([ScanService.java#L272-L299](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java#L272-L299)): nếu phát hiện nhiễm mã độc sau commit, gọi `quarantine()` đưa tệp ra thư mục/bucket cách ly (`QUARANTINED`) hoặc xóa, rồi handler trả `550`.
   - `#L193-L196`: Nếu là tệp mới (`isNew`), gọi `session.acl().recordOwner(session.aclPath(target), session.getUser().name())` để mặc định chỉ người tải lên (và admin/file_manager) thấy/truy cập được cho tới khi `SITE SHARE`.
   - `#L197-L199`: Trả `226 Closing data connection` và ghi audit `UPLOAD`.

---

<a id="9-giai-doan-7-quan-ly-thu-muc-tep--thong-tin"></a>
## 9. GIAI ĐOẠN 7: QUẢN LÝ THƯ MỤC, TỆP & THÔNG TIN

### Cơ chế cốt lõi: Chống Path Traversal (`PathResolver.java`)
Mọi lệnh nhận tham số đường dẫn từ client đều đi qua `PathResolver.resolve(currentDir, userInput)` tại [PathResolver.java#L45-L61](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/PathResolver.java#L45-L61):
- `#L46-L55`: Đổi `\` thành `/`. Nếu bắt đầu bằng `/` thì tính từ `rootDir` (gốc của user, không phải gốc `/` của OS); ngược lại tính từ `currentDir`.
- `#L56-L60`: Gọi `base.resolve(input).normalize()` để rút gọn `..` và `.`. Nếu `!candidate.startsWith(rootDir)` → ném `SecurityException("Path traversal attempt")`, ngăn chặn tuyệt đối kiểu tấn công `../../../etc/passwd`.

### Chi tiết luồng từng lệnh:

| Lệnh | File & Dòng code | Luồng gọi hàm & Ý nghĩa |
|---|---|---|
| `PWD` | [PwdCommandHandler.java#L14-L17](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PwdCommandHandler.java#L14-L17) | `session.getCurrentDir()` → `pathResolver.toVirtualPath()` ([PathResolver.java#L64-L68](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/fs/PathResolver.java#L64-L68)) đổi đường dẫn thật thành đường dẫn ảo dạng `"/home/alice"` rồi trả `257` (giấu cấu trúc thư mục thật của máy chủ). |
| `CWD` | [CwdCommandHandler.java#L22-L39](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/CwdCommandHandler.java#L22-L39) | `#L28`: `pathResolver.resolve(currentDir, arg)` → `#L29-L32`: kiểm `store().isDirectory(target) && session.can(target, Perm.READ)` (không có quyền cũng trả `550 Directory not found` để không lộ thư mục) → `#L33-L35`: `setCurrentDir(target)` và trả `250`. |
| `CDUP` | [CdupCommandHandler.java#L17-L19](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/CdupCommandHandler.java#L17-L19) | Gọi thẳng `new CwdCommandHandler().handle(session, "..")` để lùi lên thư mục cha (an toàn trong `rootDir` nhờ `PathResolver`). |
| `MKD` | [MkdCommandHandler.java#L22-L47](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/MkdCommandHandler.java#L22-L47) | `#L28-L32`: `resolve()` và kiểm tra chưa tồn tại (`550` nếu có rồi) → `#L33-L37`: kiểm tra `session.canMkdir(target.getParent())` → `#L38-L41`: `store().mkdir(target)`, `acl().recordOwner(aclPath, user.name())` (người tạo là chủ sở hữu), trả `257` + audit `MKDIR`. |
| `RMD` | [RmdCommandHandler.java#L24-L56](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RmdCommandHandler.java#L24-L56) | `#L30-L38`: `resolve()`, kiểm `isDirectory()`, cấm xóa `currentDir` hoặc `rootDir` → `#L39-L43`: kiểm `session.canDelete(target)` → `#L44-L48`: `store().delete(target)` (chỉ xóa được nếu rỗng, không rỗng bắt `DirectoryNotEmptyException` `#L51-L52`), đồng bộ xóa DB bằng `acl().removeTree(...)` ([AclService.java#L286-L300](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L286-L300)) & `scan().removed(...)` ([ScanService.java#L508-L517](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java#L508-L517)), trả `250` + audit `RMDIR`. |
| `DELE` | [DeleCommandHandler.java#L23-L49](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/DeleCommandHandler.java#L23-L49) | `#L29-L33`: `resolve()`, kiểm `isFile()` → `#L34-L38`: kiểm `session.canDelete(target)` → `#L39-L43`: `store().delete(target)`, gọi `acl().removeTree(...)` và `scan().removed(...)` để dọn sạch bản ghi trong `file_owner`, `file_acl` và `files`, trả `250` + audit `DELETE`. |
| `RNFR` | [RnfrCommandHandler.java#L22-L42](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RnfrCommandHandler.java#L22-L42) | `#L28-L32`: `resolve()`, kiểm tồn tại và không phải `rootDir` → `#L33-L36`: kiểm `session.canDo("file:rename", source, Perm.WRITE)` → `#L37-L38`: lưu `session.setRenameFrom(source)` và trả `350 Ready for RNTO`. |
| `RNTO` | [RntoCommandHandler.java#L24-L59](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RntoCommandHandler.java#L24-L59) | `#L25-L30`: Lấy và xóa ngay `renameFrom` (nếu `null` trả `503 Send RNFR first`) → `#L37-L45`: `resolve()` đích, kiểm chưa tồn tại (`553` nếu đã có), kiểm `canDo("file:rename", target.getParent(), Perm.WRITE)` → `#L46-L51`: `store().move(source, target)`, gọi `acl().moveTree(oldKey, newKey)` ([AclService.java#L303-L319](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L303-L319)) & `scan().moved(oldKey, newKey)` ([ScanService.java#L520-L531](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java#L520-L531)) để toàn bộ chủ sở hữu, quyền chia sẻ và trạng thái quét virus đi theo tệp/thư mục mới, trả `250` + audit `RENAME`. |
| `SIZE` | [SizeCommandHandler.java#L23-L40](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SizeCommandHandler.java#L23-L40) | `#L29-L34`: `resolve()`, kiểm `isFile() && can(READ)` → trả `213` kèm `store().size(target)`. |
| `MDTM` | [MdtmCommandHandler.java#L28-L45](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/MdtmCommandHandler.java#L28-L45) | `#L34-L39`: `resolve()`, kiểm `isFile() && can(READ)` → định dạng `store().lastModified(target)` theo `yyyyMMddHHmmss` (UTC), trả `213`. |

---

<a id="10-giai-doan-8-tinh-nang-mo-rong--bao-mat-site-commands"></a>
## 10. GIAI ĐOẠN 8: TÍNH NĂNG MỞ RỘNG & BẢO MẬT (`SITE` COMMANDS)

Tất cả lệnh mở rộng đi qua `SiteCommandHandler.handle()` tại [SiteCommandHandler.java#L55-L68](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L55-L68), tách sub-command rồi điều hướng vào 6 hàm con:

| Lệnh con | Hàm & Dòng code | Luồng thực thi & Ý nghĩa |
|---|---|---|
| `SITE SHARE <file> <user> <PERM>` | `share()` ([SiteCommandHandler.java#L73-L118](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L73-L118)) | `#L79-L87`: Tách 2 token cuối làm `<user>` và `<PERM>` (nhờ vậy tên `<file>` có thể chứa khoảng trắng), parse `READ`/`DOWNLOAD`/`WRITE`/`NONE`.<br>`#L88-L105`: Gọi `resolveVisible()` (`#L283-L299`), kiểm `session.canShare(real)` (nếu tệp cũ chưa có chủ mà user là `canManage` thì tự nhận quyền sở hữu `#L94-L96`), kiểm `acl.userExists(targetUser)`.<br>`#L106-L117`: Gọi `acl.revoke()` (nếu `NONE`, [AclService.java#L261-L268](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L261-L268)) hoặc `acl.grant()` ([AclService.java#L248-L258](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L248-L258) upsert vào `file_acl`), trả `200` + audit `SHARE`. |
| `SITE USERS <prefix>` | `users()` ([SiteCommandHandler.java#L121-L128](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L121-L128)) | Bắt buộc có tiền tố 1..32 ký tự không dấu cách (chống liệt kê toàn bộ user), gọi `acl.searchUsers(prefix, currentUser, 10)` ([AclService.java#L227-L245](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L227-L245)) trả `213` nhiều dòng để autocomplete khi share. |
| `SITE ACL <file>` | `acl()` ([SiteCommandHandler.java#L131-L152](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L131-L152)) | Gọi `resolveVisible()`, kiểm `session.canShare(real)`, gọi `acl.grants(key)` ([AclService.java#L271-L283](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/acl/AclService.java#L271-L283)) + `acl.ownerOf(key)`, trả danh sách `213`. |
| `SITE AUDIT [n] [user=...] [event=...]` | `audit()` ([SiteCommandHandler.java#L157-L186](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L157-L186)) | Kiểm `session.hasGlobalPerm("audit:view")` (`#L158-L161`, sai gọi `deny()` `#L277-L280`), giới hạn `1..200` dòng (mặc định 20), gọi `auditLog().recent(...)` ([AuditLog.java#L104-L134](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/audit/AuditLog.java#L104-L134)) truy vấn bảng `audit_events`, ghi audit `AUDIT_VIEW` và trả `213`. |
| `SITE SCAN` | `scan()` ([SiteCommandHandler.java#L189-L199](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L189-L199)) | Kiểm `session.hasGlobalPerm("scan:view")`, gọi `session.scan().report(50)` ([ScanService.java#L534-L557](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/scan/ScanService.java#L534-L557)) thống kê số lượng theo trạng thái và liệt kê các tệp chưa `CLEAN`, trả `213`. |
| `SITE BREAKGLASS GRANT\|REVOKE\|LIST` | `breakglass()` ([SiteCommandHandler.java#L204-L231](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L204-L231)) & `grantBreakglass()` ([#L234-L274](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L234-L274)) | Yêu cầu `breakglass:grant`.<br>- `LIST`: gọi `rbac.activeBreakglassReport()` ([RbacService.java#L200-L214](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/RbacService.java#L200-L214)).<br>- `REVOKE <id>`: gọi `rbac.revokeBreakglass(id)` ([RbacService.java#L191-L197](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/RbacService.java#L191-L197)) + audit.<br>- `GRANT <user> <dir> <min> <reason>`: kiểm thời hạn `1..480` phút, lý do `>= 5` ký tự, **nguyên tắc hai người** (`#L248-L253` cấm tự cấp cho chính mình), kiểm `userExists` và thư mục tồn tại, gọi `rbac.grantBreakglass(...)` ([RbacService.java#L154-L169](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/rbac/RbacService.java#L154-L169)) trả `200` + audit `BREAKGLASS_GRANT`. |

*(Các lệnh cơ bản khác: `FEAT` ở [FeatCommandHandler.java#L21-L32](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/FeatCommandHandler.java#L21-L32), `SYST` ở [SystCommandHandler.java#L14-L16](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SystCommandHandler.java#L14-L16), `NOOP` ở [NoopCommandHandler.java#L14-L16](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/NoopCommandHandler.java#L14-L16), `OPTS` ở [OptsCommandHandler.java#L17-L23](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/OptsCommandHandler.java#L17-L23).)*

---

<a id="11-giai-doan-9-dong-ket-noi-admin-ngat-phien--don-dep-tai-nguyen"></a>
## 11. GIAI ĐOẠN 9: ĐÓNG KẾT NỐI, ADMIN NGẮT PHIÊN & DỌN DẸP TÀI NGUYÊN

Kết thúc phiên có thể xảy ra theo **3 con đường**, nhưng đều hội tụ về `ClientSession.cleanup()`:

1. **Client chủ động `QUIT` ([QuitCommandHandler.java#L15-L18](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/QuitCommandHandler.java#L15-L18)):**
   - Gửi `221 Bye`, đặt `session.setState(SessionState.CLOSED)` → vòng `while` ở [ClientSession.java#L138](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L138) thoát tự nhiên.
2. **Client rớt mạng / hết idle timeout / Admin ngắt phiên từ Web:**
   - Khi Admin bấm ngắt phiên trên `admin-web`, DB đặt `kill_requested=1` trong bảng `ftp_sessions`.
   - Luồng nhịp tim chạy mỗi 5s ở [SessionRegistry.heartbeat()](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/SessionRegistry.java#L105-L121) phát hiện qua `killRequested()` (`#L108`) và gọi `s.terminateByAdmin()` ([ClientSession.java#L272-L281](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L272-L281)): ghi audit `SESSION_KILL`, gửi `421`, đóng `dataConnection`, `ioSocket` và `controlSocket` để đánh thức và làm thread của phiên thoát khỏi `reader.readLine()`.
3. **Dọn dẹp bắt buộc: `ClientSession.cleanup()` ([ClientSession.java#L250-L266](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L250-L266)):**
   - Chạy trong khối `finally` của `run()` (`#L169-L171`):
     - `#L251-L253`: Đóng `dataConnection` (giải phóng `ServerSocket` `PASV` nếu còn mở).
     - `#L254-L258`: Đóng `reader`, `writer`, `ioSocket`, `controlSocket`, đặt `state = CLOSED`.
     - `#L259-L264`: Nếu user đã đăng nhập → ghi audit `LOGOUT`; xóa phiên khỏi `SessionRegistry` (`sessions.unregister(sessionId)`).
   - Sau khi `run()` kết thúc, worker thread quay lại `ExecutorService` chờ client tiếp theo.
4. **Tắt Server (`FtpServer.stop()` — [FtpServer.java#L82-L105](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/FtpServer.java#L82-L105)):**
   - Đặt `running = false`, đóng `listener` (làm `accept()` ném `SocketException` thoát vòng lặp ở `#L72-L77`), `pool.shutdown()` chờ tối đa `5s` (`SHUTDOWN_GRACE_SECONDS`) trước khi `shutdownNow()`, cuối cùng gọi `services.sessions().stop()` ([SessionRegistry.java#L69-L75](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/SessionRegistry.java#L69-L75)) xóa sạch các dòng phiên của tiến trình này trong DB.

---

<a id="12-bang-tra-cuu-nhanh-tat-ca-lenh-ftp-di-qua-ham-nao-dong-nao"></a>
## 12. BẢNG TRA CỨU NHANH: TẤT CẢ LỆNH FTP ĐI QUA HÀM NÀO, DÒNG NÀO?

| Lệnh FTP | Handler & Dòng code | Chuỗi hàm chính được gọi qua | Mã phản hồi chính |
|---|---|---|---|
| Khởi động Server | [Main.java#L51-L87](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/Main.java#L51-L87) | `Config.load()` → `Migrator.migrate()` → `CommandRegistrations.registerAll()` → `FtpServer.start()` | Console log |
| Kết nối & Điều phối | [FtpServer.java#L64-L78](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/FtpServer.java#L64-L78) + [ClientSession.java#L128-L247](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/core/ClientSession.java#L128-L247) | `listener.accept()` → `pool.submit(session)` → `ClientSession.run()` → `dispatch()` | `220` / `500` / `502` / `530` / `534` / `451` |
| `AUTH` | [AuthCommandHandler.java#L23-L44](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/AuthCommandHandler.java#L23-L44) | `session.upgradeToTls()` → `TlsSupport.wrap()` → `openStreams()` | `234` / `502` / `503` / `504` |
| `PBSZ` | [PbszCommandHandler.java#L19-L26](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PbszCommandHandler.java#L19-L26) | `session.isTlsActive()` → `session.setPbszDone(true)` | `200` / `503` |
| `PROT` | [ProtCommandHandler.java#L19-L40](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ProtCommandHandler.java#L19-L40) | `session.setProtPrivate(true/false)` | `200` / `503` / `504` / `534` |
| `FEAT` | [FeatCommandHandler.java#L21-L32](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/FeatCommandHandler.java#L21-L32) | `session.tlsAvailable()` → `session.replyMulti()` | `211` |
| `OPTS` | [OptsCommandHandler.java#L17-L23](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/OptsCommandHandler.java#L17-L23) | Kiểm tra `"UTF8"` → `session.reply()` | `200` / `504` |
| `SYST` | [SystCommandHandler.java#L14-L16](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SystCommandHandler.java#L14-L16) | `session.reply(215, "UNIX Type: L8")` | `215` |
| `NOOP` | [NoopCommandHandler.java#L14-L16](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/NoopCommandHandler.java#L14-L16) | `session.reply(200, "Command okay")` | `200` |
| `USER` | [UserCommandHandler.java#L19-L27](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/UserCommandHandler.java#L19-L27) | `session.setPendingUsername()` → `session.setState(WAIT_PASS)` | `331` / `501` |
| `PASS` | [PassCommandHandler.java#L36-L171](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PassCommandHandler.java#L36-L171) | `UserManager.authenticate()` → `PasswordHasher.verify()` → `loginSucceeded()` (`homeResolver`, `RbacService.load`, `personalHome`, `startDir`) hoặc `loginFailed()` | `230` / `503` / `530` / `421` |
| `REIN` | [ReinCommandHandler.java#L18-L21](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ReinCommandHandler.java#L18-L21) | `session.logout()` (`ClientSession#L331-L352`) | `220` |
| `PWD` | [PwdCommandHandler.java#L14-L17](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PwdCommandHandler.java#L14-L17) | `pathResolver.toVirtualPath(session.getCurrentDir())` | `257` |
| `CWD` / `CDUP` | [CwdCommandHandler.java#L22-L39](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/CwdCommandHandler.java#L22-L39) / [CdupCommandHandler.java#L17-L19](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/CdupCommandHandler.java#L17-L19) | `PathResolver.resolve()` → `store.isDirectory()` → `session.can(READ)` → `setCurrentDir()` | `250` / `501` / `550` |
| `TYPE` | [TypeCommandHandler.java#L19-L29](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/TypeCommandHandler.java#L19-L29) | `session.setType(ASCII/BINARY)` | `200` / `504` |
| `PASV` | [PasvCommandHandler.java#L28-L53](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PasvCommandHandler.java#L28-L53) | `DataConnection.openPassive(min, max)` → `setState(DATA_READY)` | `227` / `425` |
| `PORT` | [PortCommandHandler.java#L31-L76](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/PortCommandHandler.java#L31-L76) | Kiểm IP khớp control → `DataConnection.setActiveTarget()` → `setState(DATA_READY)` | `200` / `501` |
| `LIST` / `NLST` | [ListCommandHandler.java#L29-L52](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/ListCommandHandler.java#L29-L52) / [NlstCommandHandler.java#L29-L52](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/NlstCommandHandler.java#L29-L52) | `ListingFormatter.targetDir()` → `DataConnection.establish()` → `ListingFormatter.writeListing()` → `close()` | `150` → `226` / `425` / `426` / `550` |
| `REST` | [RestCommandHandler.java#L19-L33](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RestCommandHandler.java#L19-L33) | `session.setRestartOffset(offset)` | `350` / `501` |
| `RETR` | [RetrCommandHandler.java#L32-L117](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RetrCommandHandler.java#L32-L117) | `resolveDownloadable()` (`can(READ)`, `can(DOWNLOAD)`, `ScanService.blockReason()`) → `sendFile()` (`establish`, `store.read`, buffer 8KB) | `150` → `226` / `425` / `426` / `550` |
| `STOR` / `APPE` | [StorCommandHandler.java#L47-L244](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/StorCommandHandler.java#L47-L244) | `checkWriteAccess()` → `receiveAndStore()` (`beginUpload`, `prescan` qua `ClamdClient.scan`, `commit`, `scanAfterCommit`, `recordOwner`) | `150` → `226` / `425` / `426` / `550` / `552` / `553` |
| `SIZE` | [SizeCommandHandler.java#L23-L40](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SizeCommandHandler.java#L23-L40) | `resolve()` → `isFile() && can(READ)` → `store.size()` | `213` / `501` / `550` |
| `MDTM` | [MdtmCommandHandler.java#L28-L45](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/MdtmCommandHandler.java#L28-L45) | `resolve()` → `isFile() && can(READ)` → `store.lastModified()` | `213` / `501` / `550` |
| `MKD` | [MkdCommandHandler.java#L22-L47](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/MkdCommandHandler.java#L22-L47) | `resolve()` → `canMkdir()` → `store.mkdir()` → `acl.recordOwner()` | `257` / `501` / `550` / `451` |
| `RMD` | [RmdCommandHandler.java#L24-L56](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RmdCommandHandler.java#L24-L56) | `resolve()` → `canDelete()` → `store.delete()` → `acl.removeTree()` → `scan.removed()` | `250` / `501` / `550` / `451` |
| `DELE` | [DeleCommandHandler.java#L23-L49](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/DeleCommandHandler.java#L23-L49) | `resolve()` → `canDelete()` → `store.delete()` → `acl.removeTree()` → `scan.removed()` | `250` / `501` / `550` / `451` |
| `RNFR` + `RNTO` | [RnfrCommandHandler.java#L22-L42](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RnfrCommandHandler.java#L22-L42) + [RntoCommandHandler.java#L24-L59](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/RntoCommandHandler.java#L24-L59) | `canDo("file:rename")` → `setRenameFrom()` → `store.move()` → `acl.moveTree()` → `scan.moved()` | `350` → `250` / `503` / `550` / `553` |
| `SITE` | [SiteCommandHandler.java#L55-L299](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/SiteCommandHandler.java#L55-L299) | `share()` / `users()` / `acl()` / `audit()` / `scan()` / `breakglass()` & `grantBreakglass()` | `200` / `213` / `501` / `504` / `550` / `451` |
| `QUIT` | [QuitCommandHandler.java#L15-L18](file:///mnt/01DC7E1E309A75E0/CODE/BTL_LTM/ftp/src/main/java/ftpserver/command/QuitCommandHandler.java#L15-L18) | `setState(CLOSED)` → `ClientSession.cleanup()` (`#L250-L266`) | `221` |
