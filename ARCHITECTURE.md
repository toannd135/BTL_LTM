# Kiến trúc hệ thống FTP/FTPS

Tài liệu này mô tả kiến trúc theo mã nguồn hiện tại. Báo cáo tiểu luận trình bày thiết kế và mục tiêu; khi có khác biệt, mã nguồn và cấu hình triển khai trong repository là căn cứ cho hành vi thực tế.

## 1. Tổng quan

Hệ thống gồm FTP/FTPS server, ứng dụng FTP client JavaFX, trang quản trị FastAPI và các dịch vụ lưu trữ, cơ sở dữ liệu, quét mã độc. Server tự triển khai giao thức FTP bằng Java Socket, không dùng thư viện FTP server bên ngoài.

```mermaid
flowchart LR
    C["FTP client<br/>JavaFX hoặc client khác"] -- "Control :2121<br/>Data :50000-50100 (PASV)" --> F["FTP/FTPS server<br/>Java 21"]
    A["Quản trị viên<br/>trình duyệt"] --> W["Admin web<br/>FastAPI"]
    F -- "JDBC" --> D[("PostgreSQL")]
    W --> D
    F -- "FileStore / S3 API" --> S[("SeaweedFS<br/>S3-compatible")]
    W -- "S3 API" --> S
    F -- "INSTREAM" --> AV["ClamAV clamd"]
    W -- "quét tệp" --> AV
```

Server giữ kênh điều khiển trong suốt phiên. Các thao tác `LIST`, `NLST`, `RETR`, `STOR` và `APPE` mở kênh dữ liệu riêng; cấu hình PASV mặc định sử dụng dải cổng `50000–50100`. FTPS dùng `AUTH TLS` để nâng cấp kênh điều khiển, sau đó `PBSZ 0` và `PROT P` để bảo vệ kênh dữ liệu.

## 2. Thành phần phần mềm

| Thành phần | Công nghệ | Trách nhiệm |
|---|---|---|
| FTP/FTPS server (`ftp/`) | Java 21, Maven | Xử lý lệnh, phiên, xác thực, phân quyền, truyền tệp, audit và tích hợp lưu trữ/quét mã độc |
| FTP client GUI (`ftp-client-gui/`) | Java 21, JavaFX | Giao diện kết nối, duyệt tệp và truyền tệp qua FTP/FTPS |
| Admin web (`ftp/admin-web/`) | Python, FastAPI, Jinja2 | Quản trị người dùng, vai trò, tệp, quét mã độc, audit, break-glass và phiên FTP |
| Cơ sở dữ liệu | PostgreSQL | Tài khoản, RBAC, ACL, metadata/trạng thái quét tệp, audit và phiên |
| Kho tệp | S3-compatible API; SeaweedFS trong cấu hình triển khai | Nội dung tệp chính và bucket cách ly |
| Bộ quét mã độc | ClamAV `clamd` hoặc lệnh quét được cấu hình | Quét tệp tải lên và quét lại tệp đã lưu |

### FTP server

`Main` khởi tạo cấu hình, kết nối PostgreSQL, chạy database migrations, tạo dịch vụ và đăng ký lệnh. `FtpServer` nhận kết nối TCP, tạo `ClientSession` cho từng kết nối và gửi phiên vào executor cố định 20 luồng. Trong mỗi phiên, các lệnh được đọc và xử lý tuần tự.

`CommandRegistrations` đăng ký 31 lệnh:

- Phiên và TLS: `QUIT`, `SYST`, `NOOP`, `FEAT`, `OPTS`, `AUTH`, `PBSZ`, `PROT`, `REIN`.
- Xác thực: `USER`, `PASS`.
- Tệp và thư mục: `PWD`, `CWD`, `CDUP`, `MKD`, `RMD`, `DELE`, `TYPE`, `SIZE`, `MDTM`, `RNFR`, `RNTO`.
- Kênh dữ liệu và truyền: `PASV`, `PORT`, `LIST`, `NLST`, `RETR`, `STOR`, `APPE`, `REST`.
- Mở rộng `SITE`: `SHARE`, `USERS`, `ACL`, `AUDIT`, `SCAN`, `BREAKGLASS`.

| Package | Vai trò |
|---|---|
| `core` | Vòng đời server/phiên, điều phối lệnh, trạng thái phiên và dịch vụ dùng chung |
| `command` | Một command handler cho mỗi lệnh; `SITE` gom các thao tác mở rộng |
| `data` | Thiết lập và đóng kết nối dữ liệu theo PASV hoặc PORT |
| `auth` | Tài khoản, xác thực và băm mật khẩu PBKDF2-HMAC-SHA256 |
| `rbac`, `acl` | Quyền theo vai trò/phạm vi và quyền trên từng tệp |
| `fs` | `FileStore`, backend local/S3 và ánh xạ đường dẫn FTP |
| `scan` | ClamAV, trạng thái quét, quét lại và cách ly |
| `tls` | Hỗ trợ nâng cấp socket điều khiển và bảo vệ dữ liệu bằng TLS |
| `db`, `audit` | Kết nối/migrations PostgreSQL và audit |
| `config` | Đọc cấu hình file và các biến môi trường `FTP_*` |

### Client GUI

Client tách giao thức khỏi giao diện:

- `ftpclient.net`: `FtpSession` thực hiện FTP/FTPS, PASV và truyền tệp; `TlsClient` xử lý TLS; `TransferQueue` quản lý hàng đợi truyền.
- `ftpclient.ui`: cửa sổ JavaFX, trạng thái kết nối, hiển thị tệp và các tiện ích giao diện.

Các lệnh mạng chạy ngoài JavaFX Application Thread để giao diện không bị chặn trong lúc chờ server hoặc truyền tệp.

### Admin web

FastAPI dùng chung PostgreSQL với server và kết nối tới kho tệp/quarantine cùng dịch vụ quét. Các route được tách theo chức năng: đăng nhập, dashboard, người dùng, tệp, audit, break-glass và phiên. Quyền của trang quản trị được kiểm tra theo vai trò và quyền trong cơ sở dữ liệu; trang web không cung cấp thao tác tải nội dung tệp về máy quản trị.

## 3. Luồng xử lý chính

### Một phiên FTP

1. `FtpServer` nhận socket và khởi tạo `ClientSession`; server gửi `220`.
2. `ClientSession` đọc từng dòng, phân tích tên lệnh/tham số và tra handler trong `CommandRegistry`.
3. Server áp dụng các điều kiện chung: lệnh được hỗ trợ, chính sách TLS, trạng thái đăng nhập và quyền ghi cơ bản.
4. Handler giải quyết đường dẫn FTP qua `PathResolver`, kiểm tra quyền chi tiết và thực hiện thao tác.
5. Phản hồi điều khiển được gửi qua kênh control; dữ liệu danh sách/tệp đi qua socket data riêng.
6. Khi phiên kết thúc, server đóng socket và dọn tài nguyên của phiên.

### Phân quyền và audit

`USER`/`PASS` xác thực tài khoản trong PostgreSQL. Mật khẩu được lưu dưới dạng PBKDF2-HMAC-SHA256 có salt. Sau đăng nhập, quyền RBAC được nạp theo vai trò và scope; các thao tác tệp còn được đối chiếu với ACL và quyền sở hữu. Break-glass cấp quyền tệp tạm thời theo phạm vi và thời hạn.

Audit được ghi vào `logs/audit.log` và bảng `audit_events`. Admin web đọc audit từ PostgreSQL; các thao tác quản trị cũng được ghi nhận.

### Tải lên, tải xuống và quét

```mermaid
sequenceDiagram
    participant C as FTP client
    participant F as FTP server
    participant AV as ClamAV
    participant S as FileStore
    participant D as PostgreSQL
    C->>F: STOR qua control
    C->>F: Nội dung qua data socket
    F->>S: beginUpload vào vùng tạm
    F->>AV: Quét trước commit nếu scanner khả dụng
    alt Phát hiện mã độc
        F->>S: Hủy vùng tạm (STOR thường)
        F->>D: Ghi trạng thái/audit
        F-->>C: Từ chối tải lên
    else Sạch hoặc cần quét sau commit
        F->>S: commit
        F->>D: Cập nhật metadata và trạng thái quét
        F-->>C: 226
    end
```

- `STOR` nhận dữ liệu vào upload tạm. Khi scanner có thể prescan, nội dung được quét trước khi commit; nếu bị phát hiện nhiễm, upload thường bị hủy.
- `APPE` và `REST` ghi tiếp vào tệp đích để hỗ trợ nối/tải tiếp, sau đó quét; vì vậy đường đi này không có cùng bảo đảm prescan trước commit như `STOR` thông thường.
- Server lưu metadata/trạng thái quét như `PENDING`, `CLEAN`, `INFECTED` hoặc `QUARANTINED`. Khi `scan.enforce=true`, tệp `PENDING` bị chặn tải xuống; tệp nhiễm/cách ly không được tải xuống.
- Nếu scanner không khả dụng hoặc kết quả quét không xác định, tệp có thể được giữ ở trạng thái `PENDING`; cấu hình enforce quyết định việc chặn tải xuống.
- `RETR` kiểm tra đường dẫn, quyền đọc/tải xuống và trạng thái quét, sau đó truyền theo các khối 8192 byte. `REST` hỗ trợ tiếp tục tải.
- Quét lại có thể được cấu hình bằng `scan.rescan_days`. Admin web hỗ trợ quét, cách ly, khôi phục và xóa tệp.

## 4. Lưu trữ và dữ liệu

Server thao tác nội dung tệp qua giao diện `FileStore`. Cấu hình triển khai trong `ftp/docker-compose.yml` chọn S3-compatible storage, dùng SeaweedFS với bucket chính `ftp-files` và bucket cách ly `ftp-files-quarantine`. Terraform/Ansible cũng triển khai SeaweedFS phía storage.

**Lưu ý về mã nguồn:** hiện vẫn có `LocalFileStore` và `storage.type=local` bên cạnh `S3FileStore`; admin web cũng còn local backend làm mặc định nếu không cấu hình `FTP_S3_ENDPOINT`. Các cấu hình Compose/Ansible được kiểm tra ở repository chọn S3. Khi dùng S3, một số thao tác upload/quét tạo bản tạm cục bộ rồi xóa sau khi hoàn tất; đây không phải backend lưu trữ nội dung bền vững.

PostgreSQL là cơ sở dữ liệu bắt buộc của FTP server. Migrations nằm trong `ftp/src/main/resources/db/migration/`; admin web dùng lại các bảng này và không tự chạy migrations. Một số nhóm dữ liệu chính:

| Nhóm dữ liệu | Ví dụ |
|---|---|
| Tài khoản và phân quyền | `users`, `roles`, `permissions`, `user_roles`, `role_permissions`, ACL |
| Tệp và quét mã độc | `files`, trạng thái, checksum, thời điểm quét và đường dẫn cách ly |
| Kiểm toán và phiên | `audit_events`, `ftp_sessions`, break-glass grants |

## 5. Triển khai tham chiếu

Repository có cấu hình Docker Compose cho môi trường phát triển và Terraform/Ansible cho triển khai Azure:

```mermaid
flowchart LR
    Internet["FTP clients"] --> APP["VM ứng dụng<br/>FTP server + admin web"]
    APP --> DB[("Azure PostgreSQL")]
    APP --> STORAGE["VM dịch vụ<br/>SeaweedFS + ClamAV"]
    TF["Terraform"] --> APP
    TF --> STORAGE
    TF --> DB
    ANS["Ansible"] --> APP
    ANS --> STORAGE
```

Trong cấu hình Azure, VM ứng dụng cung cấp cổng FTP/FTPS và admin web; VM dịch vụ lưu trữ chạy SeaweedFS và ClamAV; PostgreSQL chạy trên Azure Database for PostgreSQL Flexible Server. Ansible cài đặt/cấu hình ứng dụng và dịch vụ trên các VM do Terraform tạo. Kích thước VM, quy tắc mạng, chứng thư, bí mật và địa chỉ endpoint phụ thuộc môi trường, xem [tài liệu triển khai Azure](docs/TRIEN-KHAI-AZURE.md) và các file trong `terraform/`, `ansible/`.

## 6. Cấu trúc mã nguồn

```text
ftp/
├── src/main/java/ftpserver/          FTP server Java
├── src/main/resources/db/migration/  PostgreSQL migrations
├── src/test/                         Kiểm thử server
├── admin-web/                        Ứng dụng quản trị FastAPI
├── docker-compose.yml                PostgreSQL, SeaweedFS và FTP server
└── ftpserver.conf                    Cấu hình server
ftp-client-gui/
└── src/main/java/ftpclient/          Client JavaFX
terraform/                             Khai báo hạ tầng Azure
ansible/                               Cấu hình và triển khai dịch vụ
docs/                                  Thiết kế, bảo mật và hướng dẫn triển khai
```

Tài liệu liên quan:

- [README.md](README.md): yêu cầu, cách chạy và kiểm thử dự án.
- [ftp/admin-web/README.md](ftp/admin-web/README.md): cấu hình và vận hành admin web.
- [docs/THIET-KE-AZURE.md](docs/THIET-KE-AZURE.md): sơ đồ thiết kế hạ tầng.
- [docs/TRIEN-KHAI-AZURE.md](docs/TRIEN-KHAI-AZURE.md): hướng dẫn triển khai Azure.
