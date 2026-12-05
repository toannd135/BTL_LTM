package ftpclient.net;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class FtpSession implements RemoteSession {

    private static final Pattern PASV_PATTERN = Pattern.compile("\\((\\d+,\\d+,\\d+,\\d+,\\d+,\\d+)\\)");

    private static final Pattern ROLES_PATTERN = Pattern.compile("\\(roles:\\s*([^)]*)\\)");

    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int DEFAULT_CONTROL_TIMEOUT_MS = 10_000;
    private static final String SERVICE_CLOSING = "421";
    private static final int TRANSFER_END_TIMEOUT_MS = 180_000;
    private static final int TRANSFER_BUFFER_SIZE = 8192;
    private static final String DEFAULT_ROLE = "ftp";

    private List<String> roles = new ArrayList<>();
    private final int controlTimeoutMs;
    private Socket control;
    private volatile long lastActivityNs = System.nanoTime();
    private volatile Socket activeData;
    private volatile boolean cancelled;
    private String host;
    private TlsClient tls;
    private BufferedReader reader;
    private PrintWriter writer;
    private LogListener logListener = (dir, line) -> {
    };

    public FtpSession() {
        this(DEFAULT_CONTROL_TIMEOUT_MS);
    }

    public FtpSession(int controlTimeoutMs) {
        this.controlTimeoutMs = controlTimeoutMs;
    }

    @Override
    public void setLogListener(LogListener listener) {
        this.logListener = listener;
    }

    @Override
    public void connect(String host, int port) throws IOException {
        this.host = host;
        this.tls = null;
        control = new Socket();
        control.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        control.setSoTimeout(controlTimeoutMs);
        attachStreams(control);
        readReply();
        negotiateTls(host, port);
    }

    private void attachStreams(Socket socket) throws IOException {
        reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        writer = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII), false);
    }

    private void negotiateTls(String host, int port) throws IOException {
        if (codeOf(sendAndRead("AUTH TLS")) != 234) {
            return;
        }
        try {
            TlsClient client = new TlsClient(host, port);
            control = client.wrap(control, host, port);
            control.setSoTimeout(controlTimeoutMs);
            attachStreams(control);
            tls = client;
            logListener.onLine("INFO", (client.firstUse() ? "Tin chứng chỉ máy chủ lần đầu, " : "Chứng chỉ khớp lần trước, ")
                    + "SHA-256: " + client.fingerprint());
            requireOkUnchecked(sendAndRead("PBSZ 0"), 200);
            requireOkUnchecked(sendAndRead("PROT P"), 200);
        } catch (GeneralSecurityException e) {
            throw new IOException("Không khởi tạo được TLS: " + e.getMessage(), e);
        }
    }

    private void requireOkUnchecked(String reply, int ok) throws IOException {
        if (codeOf(reply) != ok) {
            throw new IOException("Máy chủ từ chối thiết lập kênh mã hóa: " + reply);
        }
    }

    @Override
    public boolean isSecure() {
        return tls != null;
    }

    private String readReply() throws IOException {
        String reply = readFullReply();
        if (reply.startsWith(SERVICE_CLOSING + " ")) {
            close();
            throw new ConnectionLostException("Máy chủ đã đóng kết nối: " + replyText(reply), null);
        }
        return reply;
    }

    private String readFullReply() throws IOException {
        String line = readControlLine();
        logListener.onLine("RECV", line);
        if (line.length() >= 4 && line.charAt(3) == '-') {
            String end = line.substring(0, 3) + " ";
            StringBuilder sb = new StringBuilder(line);
            String next;
            do {
                next = readControlLine();
                logListener.onLine("RECV", next);
                sb.append('\n').append(next);
            } while (!next.startsWith(end));
            return sb.toString();
        }
        return line;
    }

    private String readReply(int timeoutMs) throws IOException {
        control.setSoTimeout(timeoutMs);
        try {
            return readReply();
        } finally {
            if (!control.isClosed()) {
                control.setSoTimeout(controlTimeoutMs);
            }
        }
    }

    private String readControlLine() throws IOException {
        String line;
        try {
            line = reader.readLine();
        } catch (IOException e) {
            throw connectionLost(e);
        }
        if (line == null) {
            throw connectionLost(new EOFException("Máy chủ đã đóng kết nối"));
        }
        lastActivityNs = System.nanoTime();
        return line;
    }

    private ConnectionLostException connectionLost(IOException cause) {
        close();
        String why = cause instanceof SocketTimeoutException
                ? "Máy chủ không trả lời quá " + controlTimeoutMs / 1000 + " giây"
                : cause.getMessage();
        return new ConnectionLostException("Mất kết nối tới máy chủ: " + why, cause);
    }

    private String sendAndRead(String command) throws IOException {
        String logged = command.startsWith("PASS") ? "PASS ****" : command;
        logListener.onLine("SEND", logged);
        writer.print(command + "\r\n");
        writer.flush();
        if (writer.checkError()) {
            throw connectionLost(new SocketException("không gửi được lệnh"));
        }
        lastActivityNs = System.nanoTime();
        return readReply();
    }

    private static int codeOf(String reply) {
        return Integer.parseInt(reply.substring(0, 3));
    }

    private static String replyText(String reply) {
        return reply.length() > 4 ? reply.substring(4) : reply;
    }

    private String requireOk(String reply, int... okCodes) throws FtpException {
        int code = codeOf(reply);
        for (int ok : okCodes) {
            if (code == ok) {
                return reply;
            }
        }
        throw new FtpException(code, replyText(reply));
    }

    @Override
    public String login(String user, String pass) throws IOException, FtpException {
        requireOk(sendAndRead("USER " + user), 331, 230);
        String reply = requireOk(sendAndRead("PASS " + pass), 230);
        roles = parseRoles(reply);
        return roles.isEmpty() ? DEFAULT_ROLE : String.join(", ", roles);
    }

    static List<String> parseRoles(String reply) {
        Matcher m = ROLES_PATTERN.matcher(reply);
        List<String> out = new ArrayList<>();
        if (m.find()) {
            for (String r : m.group(1).split(",")) {
                if (!r.isBlank()) {
                    out.add(r.trim());
                }
            }
        }
        return out;
    }

    @Override
    public List<String> roles() {
        return List.copyOf(roles);
    }

    private boolean hasRole(String name) {
        for (String r : roles) {
            if (r.equals(name) || r.startsWith(name + "@")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String site(String args) throws IOException, FtpException {
        String reply = sendAndRead("SITE " + args);
        if (codeOf(reply) >= 400) {
            throw new FtpException(codeOf(reply), replyText(reply));
        }
        return reply;
    }

    @Override
    public String pwd() throws IOException, FtpException {
        String reply = requireOk(sendAndRead("PWD"), 257);
        int start = reply.indexOf('"');
        int end = reply.indexOf('"', start + 1);
        return reply.substring(start + 1, end);
    }

    @Override
    public void cwd(String path) throws IOException, FtpException {
        requireOk(sendAndRead("CWD " + path), 250);
    }

    @Override
    public void cdup() throws IOException, FtpException {
        requireOk(sendAndRead("CDUP"), 250);
    }

    @Override
    public void mkd(String name) throws IOException, FtpException {
        requireOk(sendAndRead("MKD " + name), 257);
    }

    @Override
    public void rmd(String name) throws IOException, FtpException {
        requireOk(sendAndRead("RMD " + name), 250);
    }

    @Override
    public void dele(String name) throws IOException, FtpException {
        requireOk(sendAndRead("DELE " + name), 250);
    }

    @Override
    public void rename(String from, String to) throws IOException, FtpException {
        requireOk(sendAndRead("RNFR " + from), 350);
        requireOk(sendAndRead("RNTO " + to), 250);
    }

    private Socket secureData(Socket data) throws IOException {
        return tls == null ? data : tls.wrap(data, host, data.getPort());
    }

    private Socket openPassiveDataSocket() throws IOException, FtpException {
        String reply = requireOk(sendAndRead("PASV"), 227);
        Matcher m = PASV_PATTERN.matcher(reply);
        if (!m.find()) {
            throw new FtpException(500, "Không đọc được địa chỉ PASV: " + reply);
        }
        String[] numbers = m.group(1).split(",");
        String ip = numbers[0] + "." + numbers[1] + "." + numbers[2] + "." + numbers[3];
        int port = Integer.parseInt(numbers[4]) * 256 + Integer.parseInt(numbers[5]);
        Socket data = new Socket();
        data.connect(new InetSocketAddress(ip, port), CONNECT_TIMEOUT_MS);
        return data;
    }

    @Override
    public List<RemoteFile> list() throws IOException, FtpException {
        Socket data = openPassiveDataSocket();
        requireOk(sendAndRead("LIST"), 150, 125);
        data = secureData(data);
        List<RemoteFile> result = new ArrayList<>();
        try (BufferedReader dr = new BufferedReader(
                new InputStreamReader(data.getInputStream(), StandardCharsets.US_ASCII))) {
            String line;
            while ((line = dr.readLine()) != null) {
                RemoteFile f = parseLine(line);
                if (f != null) {
                    result.add(f);
                }
            }
        } finally {
            data.close();
        }
        requireOk(readReply(), 226);
        return result;
    }

    private static RemoteFile parseLine(String line) {
        String[] parts = line.trim().split("\\s+", 9);
        if (parts.length < 9) {
            return null;
        }
        boolean dir = parts[0].startsWith("d");
        long size;
        try {
            size = Long.parseLong(parts[4]);
        } catch (NumberFormatException e) {
            size = 0;
        }
        String modified = parts[5] + " " + parts[6] + " " + parts[7];
        String name = parts[8];
        return new RemoteFile(name, size, modified, dir, parts[0], parts[2], parts[3]);
    }

    public void retr(String remoteName, OutputStream out, LongConsumer onBytes) throws IOException, FtpException {
        Socket data = openPassiveDataSocket();
        requireOk(sendAndRead("RETR " + remoteName), 150, 125);
        data = secureData(data);
        pump(data, data.getInputStream(), out, onBytes, false);
        requireOk(readReply(TRANSFER_END_TIMEOUT_MS), 226);
    }

    public void stor(String remoteName, InputStream in, LongConsumer onBytes) throws IOException, FtpException {
        Socket data = openPassiveDataSocket();
        requireOk(sendAndRead("STOR " + remoteName), 150, 125);
        data = secureData(data);
        pump(data, in, data.getOutputStream(), onBytes, true);
        requireOk(readReply(TRANSFER_END_TIMEOUT_MS), 226);
    }

    private void pump(Socket data, InputStream in, OutputStream out, LongConsumer onBytes, boolean sending)
            throws IOException {
        cancelled = false;
        activeData = data;
        try {
            byte[] buf = new byte[TRANSFER_BUFFER_SIZE];
            int n;
            long total = 0;
            while (!cancelled && (n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                total += n;
                onBytes.accept(total);
            }
            out.flush();
            if (sending && !cancelled) {
                finishSending(data);
            }
        } catch (IOException e) {
            if (!cancelled) {
                throw e;
            }
        } finally {
            activeData = null;
            data.close();
        }
        if (cancelled) {
            readReply(TRANSFER_END_TIMEOUT_MS);
            throw new CancelledException("Đã hủy truyền");
        }
    }

    private static void finishSending(Socket data) throws IOException {
        data.shutdownOutput();
        data.setSoTimeout(TRANSFER_END_TIMEOUT_MS);
        InputStream drain = data.getInputStream();
        byte[] skip = new byte[1024];
        while (drain.read(skip) != -1) {
        }
    }

    @Override
    public void noop() throws IOException, FtpException {
        requireOk(sendAndRead("NOOP"), 200);
    }

    @Override
    public long idleMillis() {
        return (System.nanoTime() - lastActivityNs) / 1_000_000;
    }

    @Override
    public void quit() {
        try {
            if (writer != null) {
                sendAndRead("QUIT");
            }
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        try {
            if (control != null) {
                control.close();
            }
        } catch (IOException ignored) {
        }
    }

    @Override
    public String download(String name, Path dest, long expectedSize, Progress progress)
            throws IOException, FtpException {
        try (OutputStream out = Files.newOutputStream(dest)) {
            retr(name, out, bytes -> progress.update(bytes, Math.max(expectedSize, 1)));
        } catch (CancelledException e) {
            Files.deleteIfExists(dest);
            throw e;
        }
        return transferNote();
    }

    @Override
    public String upload(String name, Path src, Progress progress) throws IOException, FtpException {
        long total = Math.max(Files.size(src), 1);
        try (InputStream in = Files.newInputStream(src)) {
            stor(name, in, bytes -> progress.update(bytes, total));
        }
        return transferNote();
    }

    private String transferNote() {
        return tls != null ? "FTPS (mã hóa TLS)" : "FTP thường (không mã hóa)";
    }

    @Override
    public boolean canWrite() {
        return roles.isEmpty() || hasRole("file_manager") || hasRole("employee");
    }

    @Override
    public boolean canDelete() {
        return roles.isEmpty() || hasRole("file_manager") || hasRole("employee");
    }

    @Override
    public boolean supportsResume() {
        return false;
    }

    @Override
    public void cancelTransfer() {
        Socket data = activeData;
        if (data == null) {
            return;
        }
        cancelled = true;
        try {
            data.setSoLinger(true, 0);
            data.close();
        } catch (IOException ignored) {
        }
    }
}
