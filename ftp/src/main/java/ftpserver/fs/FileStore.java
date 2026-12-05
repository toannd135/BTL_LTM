package ftpserver.fs;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface FileStore {

    String describe();

    boolean exists(Path p);
    boolean isDirectory(Path p);
    boolean isFile(Path p);
    long size(Path p) throws IOException;
    Instant lastModified(Path p) throws IOException;

    List<FileInfo> list(Path dir) throws IOException;

    void mkdir(Path dir) throws IOException;
    void mkdirs(Path dir) throws IOException;

    void delete(Path p) throws IOException;

    void move(Path from, Path to) throws IOException;

    InputStream read(Path file, long offset) throws IOException;

    Upload beginUpload(Path target, boolean append, long offset, String tag) throws IOException;

    default Optional<Path> localPath(Path p) {
        return Optional.empty();
    }

    default String quarantine(Path file, String name) throws IOException {
        throw new IOException("quarantine not configured");
    }

    record FileInfo(String name, boolean directory, long size, Instant modified) {}

    interface Upload {
        OutputStream stream();
        InputStream reopen() throws IOException;
        void commit() throws IOException;
        void abort();
    }
}
