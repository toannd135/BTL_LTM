package ftpclient.net;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public interface RemoteSession extends Closeable {

    interface LogListener {
        void onLine(String direction, String line);
    }

    interface Progress {
        void update(long done, long total);
    }

    class CancelledException extends IOException {
        public CancelledException(String message) {
            super(message);
        }
    }

    class ConnectionLostException extends IOException {
        public ConnectionLostException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    void setLogListener(LogListener listener);

    void connect(String host, int port) throws IOException;

    String login(String user, String pass) throws IOException, FtpException;

    List<String> roles();

    String site(String args) throws IOException, FtpException;

    String pwd() throws IOException, FtpException;

    void cwd(String path) throws IOException, FtpException;

    void cdup() throws IOException, FtpException;

    void mkd(String name) throws IOException, FtpException;

    void rmd(String name) throws IOException, FtpException;

    void dele(String name) throws IOException, FtpException;

    void rename(String from, String to) throws IOException, FtpException;

    List<RemoteFile> list() throws IOException, FtpException;

    String download(String name, Path dest, long expectedSize, Progress progress) throws IOException, FtpException;

    String upload(String name, Path src, Progress progress) throws IOException, FtpException;

    void noop() throws IOException, FtpException;

    long idleMillis();

    void quit();

    @Override
    void close();


    boolean canWrite();

    default boolean canMkdir() {
        return canWrite();
    }

    boolean canDelete();

    default boolean isSecure() {
        return false;
    }

    boolean supportsResume();

    void cancelTransfer();
}
