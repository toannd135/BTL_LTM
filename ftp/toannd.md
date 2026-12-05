# Phân công công việc

**Nguyễn Đức Toàn** | **B23DCCN831**

Phát triển kênh điều khiển (Control Channel) của FTP server, bao gồm tiếp nhận và xử lý lệnh FTP, quản lý trạng thái phiên, điều phối xác thực và phân quyền người dùng, đồng thời ghi nhật ký kiểm toán các sự kiện.

## Các phần thực hiện

- **Xử lý giao thức FTP:** đăng ký và điều phối lệnh FTP; xây dựng các handler cho nhóm lệnh xác thực, điều khiển thư mục, truyền dữ liệu và FTPS.
- **Quản lý phiên kết nối:** tiếp nhận kết nối FTP, tạo phiên cho từng client, quản lý trạng thái phiên và xử lý vòng đời kết nối.
- **Xác thực người dùng:** xử lý `USER`/`PASS`, kiểm tra tài khoản trong cơ sở dữ liệu, xác minh mật khẩu đã băm và giới hạn số lần đăng nhập sai.
- **Phân quyền:** kết hợp RBAC theo vai trò/phạm vi với ACL theo file và thư mục; kiểm tra quyền trong phiên trước khi thực hiện thao tác.
- **Nhật ký kiểm toán:** ghi nhận các sự kiện như đăng nhập, truyền/xóa/đổi tên file và truy cập bị từ chối; hỗ trợ lưu log ra file và cơ sở dữ liệu.

## Các module mã nguồn liên quan

- Giao thức và phiên: [`FtpServer.java`](./src/main/java/ftpserver/core/FtpServer.java), [`ClientSession.java`](./src/main/java/ftpserver/core/ClientSession.java), [`CommandRegistry.java`](./src/main/java/ftpserver/core/CommandRegistry.java), [`CommandRegistrations.java`](./src/main/java/ftpserver/core/CommandRegistrations.java), [`command/`](./src/main/java/ftpserver/command/)
- Xác thực: [`UserManager.java`](./src/main/java/ftpserver/auth/UserManager.java), [`PasswordHasher.java`](./src/main/java/ftpserver/auth/PasswordHasher.java), [`User.java`](./src/main/java/ftpserver/auth/User.java), [`USER` handler](./src/main/java/ftpserver/command/UserCommandHandler.java), [`PASS` handler](./src/main/java/ftpserver/command/PassCommandHandler.java)
- Phân quyền: [`AclService.java`](./src/main/java/ftpserver/acl/AclService.java), [`RbacService.java`](./src/main/java/ftpserver/rbac/RbacService.java), [`Perm.java`](./src/main/java/ftpserver/acl/Perm.java)
- Kiểm toán: [`AuditLog.java`](./src/main/java/ftpserver/audit/AuditLog.java), kết hợp với các điểm ghi sự kiện trong [`ClientSession.java`](./src/main/java/ftpserver/core/ClientSession.java) và command handlers.

## Các class Toàn cần học

Nên học theo luồng xử lý trước, sau đó đi sâu vào các nhóm chức năng mình phụ trách:

1. **Luồng server, phiên và dispatch lệnh:** [`Main`](./src/main/java/ftpserver/Main.java), [`Config`](./src/main/java/ftpserver/config/Config.java), [`FtpServer`](./src/main/java/ftpserver/core/FtpServer.java), [`ClientSession`](./src/main/java/ftpserver/core/ClientSession.java), [`SessionState`](./src/main/java/ftpserver/core/SessionState.java), [`SessionRegistry`](./src/main/java/ftpserver/core/SessionRegistry.java), [`Services`](./src/main/java/ftpserver/core/Services.java), [`CommandHandler`](./src/main/java/ftpserver/core/CommandHandler.java), [`CommandRegistry`](./src/main/java/ftpserver/core/CommandRegistry.java), [`CommandRegistrations`](./src/main/java/ftpserver/core/CommandRegistrations.java), [`FtpReply`](./src/main/java/ftpserver/core/FtpReply.java).
2. **Handler các lệnh Toàn phụ trách:** [`UserCommandHandler`](./src/main/java/ftpserver/command/UserCommandHandler.java), [`PassCommandHandler`](./src/main/java/ftpserver/command/PassCommandHandler.java), [`ReinCommandHandler`](./src/main/java/ftpserver/command/ReinCommandHandler.java), [`PwdCommandHandler`](./src/main/java/ftpserver/command/PwdCommandHandler.java), [`CwdCommandHandler`](./src/main/java/ftpserver/command/CwdCommandHandler.java), [`CdupCommandHandler`](./src/main/java/ftpserver/command/CdupCommandHandler.java), [`MkdCommandHandler`](./src/main/java/ftpserver/command/MkdCommandHandler.java), [`RmdCommandHandler`](./src/main/java/ftpserver/command/RmdCommandHandler.java), [`DeleCommandHandler`](./src/main/java/ftpserver/command/DeleCommandHandler.java), [`RnfrCommandHandler`](./src/main/java/ftpserver/command/RnfrCommandHandler.java), [`RntoCommandHandler`](./src/main/java/ftpserver/command/RntoCommandHandler.java), [`SizeCommandHandler`](./src/main/java/ftpserver/command/SizeCommandHandler.java), [`MdtmCommandHandler`](./src/main/java/ftpserver/command/MdtmCommandHandler.java), [`QuitCommandHandler`](./src/main/java/ftpserver/command/QuitCommandHandler.java), [`SystCommandHandler`](./src/main/java/ftpserver/command/SystCommandHandler.java), [`NoopCommandHandler`](./src/main/java/ftpserver/command/NoopCommandHandler.java), [`FeatCommandHandler`](./src/main/java/ftpserver/command/FeatCommandHandler.java), [`OptsCommandHandler`](./src/main/java/ftpserver/command/OptsCommandHandler.java), [`SiteCommandHandler`](./src/main/java/ftpserver/command/SiteCommandHandler.java).
3. **Xác thực, phân quyền và audit:** [`UserManager`](./src/main/java/ftpserver/auth/UserManager.java), [`PasswordHasher`](./src/main/java/ftpserver/auth/PasswordHasher.java), [`User`](./src/main/java/ftpserver/auth/User.java), [`AclService`](./src/main/java/ftpserver/acl/AclService.java), [`Perm`](./src/main/java/ftpserver/acl/Perm.java), [`RbacService`](./src/main/java/ftpserver/rbac/RbacService.java), [`AuditLog`](./src/main/java/ftpserver/audit/AuditLog.java).
4. **Lớp nền cho thao tác file và dữ liệu:** [`PathResolver`](./src/main/java/ftpserver/fs/PathResolver.java), [`FileStore`](./src/main/java/ftpserver/fs/FileStore.java), [`Database`](./src/main/java/ftpserver/db/Database.java), [`Migrator`](./src/main/java/ftpserver/db/Migrator.java). Cần hiểu cách handler dùng các lớp này; không nhất thiết phải học sâu từng backend lưu trữ.
5. **Phối hợp với phần truyền dữ liệu/FTPS:** đọc cách [`ClientSession`](./src/main/java/ftpserver/core/ClientSession.java) tương tác với [`AuthCommandHandler`](./src/main/java/ftpserver/command/AuthCommandHandler.java), [`PbszCommandHandler`](./src/main/java/ftpserver/command/PbszCommandHandler.java), [`ProtCommandHandler`](./src/main/java/ftpserver/command/ProtCommandHandler.java), [`TlsSupport`](./src/main/java/ftpserver/tls/TlsSupport.java) và [`ScanService`](./src/main/java/ftpserver/scan/ScanService.java); Thanh phụ trách chính việc triển khai FTPS, truyền dữ liệu và quét mã độc.

## Phân công lệnh FTP

- **Nguyễn Đức Toàn | B23DCCN831 | 25%:** Phát triển bộ xử lý lệnh FTP và kênh điều khiển; quản lý phiên kết nối; xây dựng cơ chế xác thực và phân quyền RBAC/ACL; triển khai ghi nhật ký kiểm toán. Phụ trách các lệnh `USER`, `PASS`, `REIN`, `PWD`, `CWD`, `CDUP`, `MKD`, `RMD`, `DELE`, `RNFR`, `RNTO`, `SIZE`, `MDTM`, `QUIT`, `SYST`, `NOOP`, `FEAT`, `OPTS`, `SITE`.
- **Nguyễn Duy Thanh | B23DCCN761 | 25%:** Phát triển kênh truyền dữ liệu; xử lý truyền và tiếp tục truyền tệp; triển khai FTPS/TLS và tích hợp quét mã độc ClamAV. Phụ trách các lệnh `PORT`, `PASV`, `LIST`, `NLST`, `RETR`, `STOR`, `APPE`, `REST`, `AUTH`, `PBSZ`, `PROT`, `TYPE`.

Hai nhóm trên bao phủ 31 lệnh được đăng ký trong server. `SITE` có nhiều lệnh con; phần quét mã độc nên phối hợp với người phụ trách ClamAV. `STOR` và `APPE` là hai lệnh nhưng dùng chung handler truyền tệp.
