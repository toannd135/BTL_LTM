package ftpclient.net;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class TransferQueue implements Closeable {

    @FunctionalInterface
    public interface Connector {
        RemoteSession open() throws IOException, FtpException;
    }

    @FunctionalInterface
    public interface Listener {
        void changed(Job job);
    }

    public enum Kind { DOWNLOAD, UPLOAD, UPLOAD_DIR }

    public enum State { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

    private static final long PROGRESS_INTERVAL_NS = TimeUnit.MILLISECONDS.toNanos(50);

    public final class Job {
        private final int id;
        private final Kind kind;
        private final String remoteDir;
        private final String remoteName;
        private final Path localPath;
        private final long expectedSize;
        private volatile State state = State.QUEUED;
        private volatile long done;
        private volatile long total;
        private volatile String current = "";
        private volatile String result = "";
        private volatile Throwable error;
        private volatile boolean cancelRequested;
        private volatile long startedNs;
        private volatile long finishedNs;
        private long lastNotifyNs;

        private Job(Kind kind, String remoteDir, String remoteName, Path localPath, long expectedSize) {
            this.id = SEQ.incrementAndGet();
            this.kind = kind;
            this.remoteDir = remoteDir;
            this.remoteName = remoteName;
            this.localPath = localPath;
            this.expectedSize = expectedSize;
            this.total = Math.max(expectedSize, 0);
        }

        public int id() { return id; }
        public Kind kind() { return kind; }
        public String remoteDir() { return remoteDir; }
        public String remoteName() { return remoteName; }
        public Path localPath() { return localPath; }
        public State state() { return state; }
        public long done() { return done; }
        public long total() { return total; }
        public String current() { return current; }
        public String result() { return result; }
        public Throwable error() { return error; }

        public long elapsedMillis() {
            long s = startedNs;
            if (s == 0) {
                return 0;
            }
            long f = finishedNs == 0 ? System.nanoTime() : finishedNs;
            return TimeUnit.NANOSECONDS.toMillis(f - s);
        }

        public boolean finished() {
            State s = state;
            return s == State.DONE || s == State.FAILED || s == State.CANCELLED;
        }

        public void cancel() {
            if (finished()) {
                return;
            }
            cancelRequested = true;
            if (state == State.RUNNING) {
                RemoteSession s = session;
                if (s != null) {
                    s.cancelTransfer();
                }
            } else {
                state = State.CANCELLED;
                listener.changed(this);
            }
        }

        private void progress(long doneBytes, long totalBytes) {
            if (cancelRequested) {
                RemoteSession s = session;
                if (s != null) {
                    s.cancelTransfer();
                }
            }
            done = doneBytes;
            if (totalBytes > 0) {
                total = totalBytes;
            }
            long now = System.nanoTime();
            if (now - lastNotifyNs >= PROGRESS_INTERVAL_NS) {
                lastNotifyNs = now;
                listener.changed(this);
            }
        }

        @Override
        public String toString() {
            return "#" + id + " " + kind + " " + remoteDir + " " + remoteName + " " + state;
        }
    }

    private static final AtomicInteger SEQ = new AtomicInteger();

    private final Connector connector;
    private final Listener listener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ftp-transfer");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger pending = new AtomicInteger();

    private volatile RemoteSession session;
    private String homeDir;
    private String currentDir;
    private volatile boolean closed;
    private int connectCount;

    public TransferQueue(Connector connector, Listener listener) {
        this.connector = connector;
        this.listener = listener;
    }

    public Job download(String remoteDir, String name, Path dest, long size) {
        return submit(new Job(Kind.DOWNLOAD, remoteDir, name, dest, size));
    }

    public Job upload(String remoteDir, Path src) {
        long size;
        try {
            size = Files.size(src);
        } catch (IOException e) {
            size = 0;
        }
        return submit(new Job(Kind.UPLOAD, remoteDir, src.getFileName().toString(), src, size));
    }

    public Job uploadDirectory(String remoteDir, Path dir) {
        return submit(new Job(Kind.UPLOAD_DIR, remoteDir, dir.getFileName().toString(), dir, 0));
    }

    public int pending() {
        return pending.get();
    }

    public int connectCount() {
        return connectCount;
    }

    private Job submit(Job job) {
        if (closed) {
            throw new IllegalStateException("Hàng đợi đã đóng");
        }
        pending.incrementAndGet();
        listener.changed(job);
        executor.submit(() -> {
            try {
                run(job);
            } finally {
                pending.decrementAndGet();
            }
        });
        return job;
    }

    private void run(Job job) {
        if (job.cancelRequested || closed) {
            job.state = State.CANCELLED;
            listener.changed(job);
            return;
        }
        job.state = State.RUNNING;
        job.startedNs = System.nanoTime();
        listener.changed(job);
        try {
            try {
                execute(job);
            } catch (IOException e) {
                if (job.cancelRequested || job.done > 0 || e instanceof RemoteSession.CancelledException) {
                    throw e;
                }
                dropSession();
                execute(job);
            }
            job.state = State.DONE;
        } catch (RemoteSession.CancelledException e) {
            job.state = State.CANCELLED;
            job.error = e;
        } catch (IOException e) {
            dropSession();
            job.state = job.cancelRequested ? State.CANCELLED : State.FAILED;
            job.error = e;
        } catch (Exception e) {
            job.state = job.cancelRequested ? State.CANCELLED : State.FAILED;
            job.error = e;
        } finally {
            job.finishedNs = System.nanoTime();
            listener.changed(job);
        }
    }

    private void execute(Job job) throws IOException, FtpException {
        RemoteSession s = ensureSession();
        goTo(s, job.remoteDir);
        switch (job.kind) {
            case DOWNLOAD -> job.result = s.download(job.remoteName, job.localPath, job.expectedSize, job::progress);
            case UPLOAD -> job.result = s.upload(job.remoteName, job.localPath, job::progress);
            case UPLOAD_DIR -> job.result = uploadDirectory(s, job);
        }
        job.progress(job.total > 0 ? job.total : job.done, job.total);
    }

    private RemoteSession ensureSession() throws IOException, FtpException {
        RemoteSession s = session;
        if (s != null) {
            return s;
        }
        s = connector.open();
        connectCount++;
        try {
            homeDir = s.pwd();
        } catch (IOException | FtpException e) {
            s.close();
            throw e;
        }
        currentDir = homeDir;
        session = s;
        return s;
    }

    private void goTo(RemoteSession s, String dir) throws IOException, FtpException {
        if (dir == null || dir.equals(currentDir)) {
            return;
        }
        try {
            s.cwd(dir);
            currentDir = dir;
        } catch (FtpException e) {
            if (!dir.equals(homeDir)) {
                throw e;
            }
            dropSession();
            ensureSession();
        }
    }

    private void dropSession() {
        RemoteSession s = session;
        session = null;
        currentDir = null;
        if (s != null) {
            s.close();
        }
    }

    private static final class DirUpload {
        int files;
        long bytes;
    }

    private String uploadDirectory(RemoteSession s, Job job) throws IOException, FtpException {
        job.total = Math.max(totalSize(job.localPath), 1);
        DirUpload sent = new DirUpload();
        String start = currentDir;
        // Đang đi sâu vào cây thư mục: nếu lỗi giữa chừng, việc sau phải CWD lại.
        currentDir = null;
        uploadTree(s, job, job.localPath, sent);
        currentDir = start;
        job.current = "";
        return sent.files + " tệp";
    }

    private static long totalSize(Path dir) throws IOException {
        try (var walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).mapToLong(f -> {
                try {
                    return Files.size(f);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        }
    }

    private void uploadTree(RemoteSession s, Job job, Path dir, DirUpload sent)
            throws IOException, FtpException {
        createAndEnter(s, dir.getFileName().toString());
        try {
            List<Path> children;
            try (var stream = Files.list(dir)) {
                children = stream.sorted().toList();
            }
            for (Path p : children) {
                if (job.cancelRequested) {
                    throw new RemoteSession.CancelledException("Đã hủy tải thư mục");
                }
                if (Files.isDirectory(p)) {
                    uploadTree(s, job, p, sent);
                } else if (Files.isRegularFile(p)) {
                    uploadFileInTree(s, job, p, sent);
                }
            }
        } catch (IOException | FtpException | RuntimeException e) {
            try {
                s.cdup();
            } catch (Exception ignored) {
            }
            throw e;
        }
        s.cdup();
    }

    private void createAndEnter(RemoteSession s, String name) throws IOException, FtpException {
        FtpException mkdError = null;
        try {
            s.mkd(name);
        } catch (FtpException e) {
            // Thư mục có thể đã tồn tại, nên thử CWD rồi mới kết luận.
            mkdError = e;
        }
        try {
            s.cwd(name);
        } catch (FtpException e) {
            if (mkdError != null && mkdError.getMessage().contains("file:mkdir")) {
                throw mkdError;
            }
            throw new FtpException(e.code(), "Không vào được thư mục '" + name
                    + "' trên máy chủ: tên này đã tồn tại nhưng là tệp hoặc thư mục bạn không có quyền đọc.");
        }
    }

    private void uploadFileInTree(RemoteSession s, Job job, Path file, DirUpload sent)
            throws IOException, FtpException {
        String name = file.getFileName().toString();
        job.current = name;
        long sentBefore = sent.bytes;
        s.upload(name, file, (done, total) -> job.progress(sentBefore + done, job.total));
        sent.bytes = sentBefore + Files.size(file);
        sent.files++;
    }

    public boolean awaitIdle(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (pending.get() > 0) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.sleep(5);
        }
        return true;
    }

    @Override
    public void close() {
        closed = true;
        RemoteSession s = session;
        if (s != null) {
            s.cancelTransfer();
        }
        executor.submit(() -> {
            RemoteSession cur = session;
            if (cur != null) {
                cur.quit();
            }
            dropSession();
        });
        executor.shutdown();
    }
}
