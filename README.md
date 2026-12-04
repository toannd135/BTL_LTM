# Hệ thống FTP/FTPS

Dự án bài tập lớn môn Lập trình mạng gồm FTP server tự triển khai bằng Java, ứng dụng FTP client giao diện JavaFX và trang quản trị web. Hạ tầng triển khai Azure được mô tả riêng trong tài liệu liên quan.

## Thành phần

| Thành phần | Thư mục | Công nghệ |
|---|---|---|
| FTP server | [`ftp/`](ftp/) | Java 21, Maven |
| FTP client GUI | [`ftp-client-gui/`](ftp-client-gui/) | Java 21, JavaFX |
| Trang quản trị | [`ftp/admin-web/`](ftp/admin-web/) | Python, FastAPI |
| Hạ tầng triển khai | [`terraform/`](terraform/), [`ansible/`](ansible/) | Terraform, Ansible |

Server cung cấp lệnh FTP, xác thực, phân quyền RBAC/ACL và audit; hỗ trợ FTPS, quét mã độc khi được cấu hình, cùng hai backend lưu trữ: local và S3-compatible. PostgreSQL được dùng cho dữ liệu tài khoản và nghiệp vụ. Docker Compose trong `ftp/` khởi chạy PostgreSQL, SeaweedFS và FTP server; trang quản trị được chạy riêng.

## Yêu cầu

- Java 21 và Maven.
- Docker Compose nếu chạy bộ server cục bộ bằng container.
- Python nếu chạy trang quản trị.

## Chạy server bằng Docker Compose

Từ thư mục `ftp/`, tạo file `.env` với các giá trị bí mật riêng cho môi trường của bạn:

```dotenv
FTP_DB_PASSWORD=<mat-khau-postgresql>
FTP_S3_ACCESS_KEY=<s3-access-key>
FTP_S3_SECRET_KEY=<s3-secret-key>
FTP_TLS_KEYSTORE_PASSWORD=<keystore-password>
```

Đảm bảo keystore `certs/ftps.p12` có sẵn và mật khẩu khớp với `FTP_TLS_KEYSTORE_PASSWORD`, sau đó chạy:

```bash
cd ftp
docker compose up --build
```

Compose bật S3 storage qua SeaweedFS. FTP server lắng nghe cổng điều khiển `2121` và dải cổng dữ liệu passive `50000–50100`. Các volume PostgreSQL, SeaweedFS và log được giữ lại khi chạy `docker compose down`; không dùng `-v` nếu muốn giữ dữ liệu.

Compose không khởi chạy trang quản trị. Cách cài đặt và chạy trang này được hướng dẫn trong [`ftp/admin-web/README.md`](ftp/admin-web/README.md).

## Build, chạy và kiểm thử

Build và kiểm thử FTP server:

```bash
cd ftp
mvn test
mvn package
```

JAR được tạo tại `ftp/target/ftpserver.jar`. Chạy trực tiếp bằng Java cần PostgreSQL, backend lưu trữ và các thiết lập tương ứng trong [`ftp/ftpserver.conf`](ftp/ftpserver.conf); truyền đường dẫn file cấu hình làm đối số nếu không chạy từ thư mục `ftp/`:

```bash
java -jar target/ftpserver.jar ftpserver.conf
```

Chạy client GUI:

```bash
cd ftp-client-gui
mvn test
mvn javafx:run
```

## Cấu hình và lưu ý

- [`ftp/ftpserver.conf`](ftp/ftpserver.conf) chứa cấu hình server. Các biến môi trường `FTP_*` có thể ghi đè các giá trị cấu hình.
- Chọn backend bằng `storage.type=local` hoặc `storage.type=s3` (có thể ghi đè bằng `FTP_STORAGE`). Compose hiện cấu hình `s3`; chạy trực tiếp cần cung cấp thông tin kết nối tương ứng.
- FTPS cần keystore PKCS12 và mật khẩu; không bật `tls.required` nếu chưa cấu hình TLS hợp lệ.
- Nếu bật `scan.enforce`, cần cấu hình `scan.clamd` hoặc `scan.command`; nếu không, server từ chối cấu hình.
- Không đưa mật khẩu, khóa S3, keystore riêng hoặc file `.env` chứa bí mật vào Git. Thay thông tin mẫu trước khi triển khai ra môi trường thật.

## Cấu trúc và tài liệu

```text
.
├── ftp/
│   ├── src/main/java/ftpserver/       Server Java: command, core, auth, acl, rbac,
│   │                                   fs, audit, scan, tls, db, config
│   ├── src/main/resources/db/migration/
│   ├── src/test/
│   ├── admin-web/                     Trang quản trị FastAPI
│   ├── scripts/                       Script kiểm thử và hỗ trợ server
│   └── docker-compose.yml
├── ftp-client-gui/
│   └── src/main/java/ftpclient/       Client JavaFX: net/ và ui/
├── terraform/                         Khai báo hạ tầng
├── ansible/                           Cấu hình và triển khai máy chủ
├── scripts/                           Script vận hành cấp dự án
├── docs/                              Tài liệu thiết kế, triển khai và bảo mật
└── ARCHITECTURE.md
```

### Tài liệu

- [`ARCHITECTURE.md`](ARCHITECTURE.md): tổng quan kiến trúc và các luồng chính.
- [`ftp/LUONG-DU-LIEU.md`](ftp/LUONG-DU-LIEU.md): luồng xử lý lệnh và truyền dữ liệu của FTP server.
- [`ftp/admin-web/README.md`](ftp/admin-web/README.md): cấu hình, quyền và cách chạy trang quản trị.
- [`docs/BAO-MAT-VA-HIEU-NANG.md`](docs/BAO-MAT-VA-HIEU-NANG.md): ghi chú bảo mật và hiệu năng.
- [`docs/THIET-KE-AZURE.md`](docs/THIET-KE-AZURE.md), [`docs/TRIEN-KHAI-AZURE.md`](docs/TRIEN-KHAI-AZURE.md): thiết kế và triển khai trên Azure.
- [`docs/PHAN-CONG-4-NGUOI.md`](docs/PHAN-CONG-4-NGUOI.md): phân công công việc.
