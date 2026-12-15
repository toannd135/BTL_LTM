package ftpserver.core;

import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import ftpserver.audit.AuditLog;
import ftpserver.auth.UserManager;
import ftpserver.config.Config;
import ftpserver.fs.PathResolver;
import ftpserver.tls.TlsSupport;


public class FtpServer {
    private static final int MAX_CONCURRENT_SESSIONS = 100;
    private static final int MAX_CONNECTIONS_PER_IP = 5;
    private static final int SHUTDOWN_GRACE_SECONDS = 5;
    private final Config config;
    private final UserManager userManager;
    private final PathResolver pathResolver;
    private final CommandRegistry registry;
    private final TlsSupport tls;
    private final AuditLog audit;
    private final Services services;
    private final ConnectionLimiter connectionLimiter =
            new ConnectionLimiter(MAX_CONCURRENT_SESSIONS, MAX_CONNECTIONS_PER_IP);
    private ServerSocket listener;
    private volatile boolean running;
    private ExecutorService pool;
    private ScheduledExecutorService preAuthScheduler;

    public FtpServer(Config config, UserManager userManager, PathResolver pathResolver, CommandRegistry registry,
                     TlsSupport tls, AuditLog audit, Services services) {
        this.config = config;
        this.userManager = userManager;
        this.pathResolver = pathResolver;
        this.registry = registry;
        this.tls = tls;
        this.audit = audit;
        this.services = services;
    }

    public void start() throws IOException {
        listener = new ServerSocket(config.controlPort());
        pool = Executors.newVirtualThreadPerTaskExecutor();
        preAuthScheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "ftp-preauth-timeouts");
            thread.setDaemon(true);
            return thread;
        });
        running = true;
        System.out.println("FTP server listening on port " + config.controlPort()
                + ", storage=" + (config.s3Enabled() ? "s3://" + config.s3().bucket() : config.rootDir())
                + ", tls=" + (tls == null ? "off" : config.tlsRequired() ? "required" : "optional"));
        if (services.sessions() != null) {
            services.sessions().start();
        }

        while (running) {
            try {
                Socket client = listener.accept();
                client.setTcpNoDelay(true);
                String clientIp = client.getInetAddress().getHostAddress();
                ConnectionLimiter.Result admission = connectionLimiter.tryAcquire(clientIp);
                if (admission != ConnectionLimiter.Result.ACQUIRED) {
                    reject(client, admission == ConnectionLimiter.Result.PER_IP_LIMIT
                            ? "Too many connections from your IP"
                            : "Server is at connection capacity");
                    continue;
                }
                try {
                    ClientSession session = new ClientSession(client, registry, userManager, pathResolver,
                            config, tls, audit, services, preAuthScheduler);
                    pool.execute(() -> {
                        try {
                            session.run();
                        } finally {
                            connectionLimiter.release(clientIp);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    connectionLimiter.release(clientIp);
                    reject(client, "Server is shutting down");
                }
            } catch (SocketException e) {
                if (running) {
                    System.err.println("accept() error: " + e.getMessage());
                }
            }
        }
    }

    public void stop() {
        running = false;
        try {
            if (listener != null && !listener.isClosed()) {
                listener.close();
            }
        } catch (IOException ignored) {
        }
        if (pool != null) {
            pool.shutdown();
            try {
                if (!pool.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)) {
                    pool.shutdownNow();
                }
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        if (preAuthScheduler != null) {
            preAuthScheduler.shutdownNow();
        }
        if (services.sessions() != null) {
            services.sessions().stop();
        }
        System.out.println("FTP server stopped");
    }

    private static void reject(Socket client, String reason) {
        try {
            OutputStream out = client.getOutputStream();
            out.write(("421 " + reason + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException e) {
            System.err.println("Could not send FTP connection rejection: " + e.getMessage());
        } finally {
            try {
                client.close();
            } catch (IOException e) {
                System.err.println("Could not close rejected FTP connection: " + e.getMessage());
            }
        }
    }
}
