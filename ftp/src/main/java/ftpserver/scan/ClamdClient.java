package ftpserver.scan;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class ClamdClient {

    public enum Verdict { CLEAN, INFECTED, ERROR }

    public record Result(Verdict verdict, String detail) {}

    private static final int DEFAULT_PORT = 3310;
    private static final int CHUNK = 64 * 1024;

    private final String host;
    private final int port;
    private final int timeoutMs;

    public ClamdClient(String host, int port, int timeoutMs) {
        this.host = host;
        this.port = port;
        this.timeoutMs = timeoutMs;
    }

    public static ClamdClient parse(String hostPort, int timeoutMs) {
        int colon = hostPort.lastIndexOf(':');
        if (colon < 0) {
            return new ClamdClient(hostPort.trim(), DEFAULT_PORT, timeoutMs);
        }
        return new ClamdClient(hostPort.substring(0, colon).trim(),
                Integer.parseInt(hostPort.substring(colon + 1).trim()), timeoutMs);
    }

    public String describe() {
        return host + ":" + port;
    }

    public Result scan(InputStream in) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            OutputStream raw = socket.getOutputStream();
            raw.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            DataOutputStream out = new DataOutputStream(raw);
            byte[] buf = new byte[CHUNK];
            int read;
            while ((read = in.read(buf)) != -1) {
                if (read == 0) {
                    continue;
                }
                out.writeInt(read);
                out.write(buf, 0, read);
            }
            out.writeInt(0);
            out.flush();
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            int b;
            while ((b = socket.getInputStream().read()) > 0) {
                reply.write(b);
            }
            return parseReply(reply.toString(StandardCharsets.UTF_8).trim());
        } catch (IOException e) {
            return new Result(Verdict.ERROR, "clamd " + describe() + ": " + e.getMessage());
        }
    }

    static Result parseReply(String reply) {
        if (reply.endsWith("OK")) {
            return new Result(Verdict.CLEAN, "clamd: OK");
        }
        if (reply.endsWith("FOUND")) {
            String signature = reply.replaceFirst("^stream:\\s*", "").replaceFirst("\\s*FOUND$", "");
            return new Result(Verdict.INFECTED, signature);
        }
        return new Result(Verdict.ERROR, reply.isEmpty() ? "clamd: empty reply" : "clamd: " + reply);
    }
}
