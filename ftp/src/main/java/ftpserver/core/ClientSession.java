package ftpserver.core;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocket;

import ftpserver.acl.AclService;
import ftpserver.acl.Perm;
import ftpserver.rbac.RbacService;
import ftpserver.scan.ScanService;
import ftpserver.audit.AuditLog;
import ftpserver.auth.User;
import ftpserver.auth.UserManager;
import ftpserver.config.Config;
import ftpserver.data.DataConnection;
import ftpserver.data.TransferType;
import ftpserver.fs.FileStore;
import ftpserver.fs.PathResolver;
import ftpserver.tls.TlsSupport;


public class ClientSession implements Runnable {

    private static final int PRE_AUTH_IDLE_TIMEOUT_MS = 14_000;
    private static final int PRE_AUTH_DEADLINE_SECONDS = 15;

    private static final Set<String> NOT_IMPLEMENTED = Set.of("ABOR");
    private static final Set<String> TLS_EXEMPT = Set.of("AUTH", "FEAT", "REIN", "QUIT", "NOOP", "SYST", "OPTS");
    private static final Set<String> DATA_COMMANDS = Set.of("LIST", "NLST", "RETR", "STOR", "APPE");
    private static final Set<String> REST_KEEP = Set.of("REST", "RETR", "STOR", "APPE", "PASV", "PORT", "TYPE");
    private static final AtomicLong COUNTER = new AtomicLong();
    private final String sessionId;
    private final Socket controlSocket;
    private Socket ioSocket;
    private final CommandRegistry registry;
    private final UserManager userManager;
    private PathResolver pathResolver;
    private final PathResolver rootResolver;
    private final Config config;
    private final TlsSupport tls;
    private final AuditLog audit;
    private final AclService acl;
    private final RbacService rbac;
    private final ScanService scan;
    private final FileStore store;
    private final SessionRegistry sessions;
    private final ScheduledExecutorService preAuthScheduler;
    private RbacService.Grants grants;
    private final Set<Long> breakglassLogged = new HashSet<>();
    private BufferedReader reader;
    private PrintWriter writer;
    private volatile SessionState state = SessionState.CONNECTED;
    private String pendingUsername;
    private User user;
    private Path currentDir;
    private TransferType type = TransferType.BINARY;
    private DataConnection dataConnection;
    private int failedLoginCount = 0;
    private boolean tlsActive;
    private boolean pbszDone;
    private boolean protPrivate;
    private long restartOffset;
    private Path renameFrom;
    private Path personalHome;

    public static final String PERSONAL_HOMES = "/home";

    public ClientSession(Socket controlSocket, CommandRegistry registry,
                          UserManager userManager, PathResolver pathResolver, Config config,
                          TlsSupport tls, AuditLog audit, Services services,
                          ScheduledExecutorService preAuthScheduler) {
        this.sessionId = "S" + COUNTER.incrementAndGet();
        this.controlSocket = controlSocket;
        this.registry = registry;
        this.userManager = userManager;
        this.pathResolver = pathResolver;
        this.rootResolver = pathResolver;
        this.config = config;
        this.tls = tls;
        this.audit = audit;
        this.acl = services.acl();
        this.rbac = services.rbac();
        this.scan = services.scan();
        this.store = services.store();
        this.sessions = services.sessions();
        this.preAuthScheduler = preAuthScheduler;
        this.ioSocket = controlSocket;
    }

    @Override
    public void run() {
        if (sessions != null) {
            sessions.register(this, remoteIp());
        }
        ScheduledFuture<?> preAuthDeadline = null;
        try {
            preAuthDeadline = preAuthScheduler.schedule(() -> {
                if (!isAuthenticated()) {
                    closeQuietly(controlSocket);
                }
            }, PRE_AUTH_DEADLINE_SECONDS, TimeUnit.SECONDS);
            ioSocket.setSoTimeout(PRE_AUTH_IDLE_TIMEOUT_MS);
            openStreams();

            reply(FtpReply.SERVICE_READY, "Service ready");

            while (state != SessionState.CLOSED) {
                String line;
                try {
                    line = reader.readLine();
                } catch (SocketTimeoutException e) {
                    reply(FtpReply.SERVICE_NOT_AVAILABLE, isAuthenticated()
                            ? "Idle timeout, closing control connection"
                            : "Login timeout, closing control connection");
                    break;
                }
                if (line == null) {
                    break;
                }
                line = line.trim();
                if (line.isEmpty()) {
                    continue;
                }

                String commandName;
                String arg;
                int spaceIndex = line.indexOf(' ');
                if (spaceIndex != -1) {
                    commandName = line.substring(0, spaceIndex).toUpperCase();
                    arg = line.substring(spaceIndex + 1).trim();
                } else {
                    commandName = line.toUpperCase();
                    arg = "";
                }

                dispatch(commandName, arg);
                if (isAuthenticated()) {
                    ioSocket.setSoTimeout(config.idleTimeoutSeconds() * 1000);
                    if (preAuthDeadline != null) {
                        preAuthDeadline.cancel(false);
                    }
                }
            }
        } catch (RejectedExecutionException e) {
            System.err.println("[" + sessionId + "] could not schedule pre-auth timeout: " + e.getMessage());
        } catch (IOException e) {
            System.err.println("[" + sessionId + "] connection error: " + e.getMessage());
        } finally {
            if (preAuthDeadline != null) {
                preAuthDeadline.cancel(false);
            }
            cleanup();
        }
    }

    private void openStreams() throws IOException {
        reader = new BufferedReader(new InputStreamReader(ioSocket.getInputStream(), StandardCharsets.UTF_8));
        writer = new PrintWriter(new OutputStreamWriter(ioSocket.getOutputStream(), StandardCharsets.UTF_8), false);
    }

    public void upgradeToTls() throws IOException {
        reply(FtpReply.AUTH_OK, "Proceed with negotiation");
        ioSocket = tls.wrap(controlSocket);
        ioSocket.setSoTimeout(PRE_AUTH_IDLE_TIMEOUT_MS);
        tlsActive = true;
        pbszDone = false;
        protPrivate = false;
        openStreams();
        audit("AUTH_TLS", ((SSLSocket) ioSocket).getSession().getProtocol(), true);
        if (sessions != null) {
            sessions.setTls(sessionId);
        }
    }

    private void dispatch(String commandName, String arg) {
        String logArg = "PASS".equals(commandName) ? "****" : arg;
        System.out.println("[" + sessionId + "] > " + commandName + " " + logArg);

        if (NOT_IMPLEMENTED.contains(commandName)) {
            reply(FtpReply.COMMAND_NOT_IMPLEMENTED, "Command not implemented");
            return;
        }
        CommandHandler handler = registry.resolve(commandName);
        if (handler == null) {
            reply(FtpReply.SYNTAX_ERROR_COMMAND, "Command unrecognized");
            return;
        }
        if (config.tlsRequired()) {
            if (!tlsActive && !TLS_EXEMPT.contains(commandName)) {
                reply(FtpReply.NOT_LOGGED_IN, "TLS required: send AUTH TLS first");
                return;
            }
            if (!protPrivate && DATA_COMMANDS.contains(commandName)) {
                reply(FtpReply.PROT_DENIED_POLICY, "Data channel must be protected: send PBSZ 0 and PROT P");
                return;
            }
        }
        if (!REST_KEEP.contains(commandName)) {
            restartOffset = 0;
        }
        if (!"RNTO".equals(commandName)) {
            renameFrom = null;
        }
        if (handler.requiresAuth() && !isAuthenticated()) {
            reply(FtpReply.NOT_LOGGED_IN, "Not logged in");
            return;
        }
        if (handler.requiresWrite() && user != null && user.readOnly()) {
            reply(FtpReply.FILE_UNAVAILABLE, "Permission denied (read-only account)");
            audit("DENIED", commandName + " " + arg + " (read-only account)", false);
            return;
        }
        try {
            handler.handle(this, arg);
        } catch (RuntimeException e) {
            System.err.println("[" + sessionId + "] handler error on " + commandName + ": " + e.getMessage());
            reply(FtpReply.LOCAL_ERROR, "Internal server error");
        }
    }

    private void cleanup() {
        if (dataConnection != null) {
            dataConnection.close();
        }
        closeQuietly(reader);
        closeQuietly(writer);
        closeQuietly(ioSocket);
        closeQuietly(controlSocket);
        state = SessionState.CLOSED;
        if (user != null) {
            audit("LOGOUT", "session closed", true);
        }
        if (sessions != null) {
            sessions.unregister(sessionId);
        }
        System.out.println("[" + sessionId + "] session closed");
    }

    void terminateByAdmin() {
        audit("SESSION_KILL", "terminated by administrator", true);
        reply(FtpReply.SERVICE_NOT_AVAILABLE, "Session terminated by administrator.");
        DataConnection dc = dataConnection;
        if (dc != null) {
            dc.close();
        }
        closeQuietly(ioSocket);
        closeQuietly(controlSocket);
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    public void reply(int code, String message) {
        if (writer == null) {
            return;
        }
        writer.print(code + " " + message + "\r\n");
        writer.flush();
    }

    public void replyMulti(int code, String first, List<String> lines, String last) {
        if (writer == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(code).append('-').append(first).append("\r\n");
        for (String l : lines) {
            sb.append(' ').append(l).append("\r\n");
        }
        sb.append(code).append(' ').append(last).append("\r\n");
        writer.print(sb);
        writer.flush();
    }

    public void audit(String event, String detail, boolean ok) {
        audit.log(sessionId, remoteIp(), user == null ? pendingUsername : user.name(), event, detail, ok);
    }

    public void auditAs(String username, String event, String detail, boolean ok) {
        audit.log(sessionId, remoteIp(), username, event, detail, ok);
    }

    private String remoteIp() {
        return controlSocket.getInetAddress() == null ? "-" : controlSocket.getInetAddress().getHostAddress();
    }

    public void     logout() {
        if (user != null) {
            audit("LOGOUT", "REIN", true);
        }
        if (dataConnection != null) {
            dataConnection.close();
            dataConnection = null;
        }
        user = null;
        grants = null;
        pendingUsername = null;
        pathResolver = rootResolver;
        currentDir = null;
        restartOffset = 0;
        renameFrom = null;
        personalHome = null;
        failedLoginCount = 0;
        state = SessionState.CONNECTED;
        if (sessions != null) {
            sessions.setUsername(sessionId, null);
        }
    }

    public boolean tlsAvailable() { return tls != null; }
    public boolean isTlsActive() { return tlsActive; }
    public boolean isPbszDone() { return pbszDone; }
    public void setPbszDone(boolean v) { this.pbszDone = v; }
    public boolean isProtPrivate() { return protPrivate; }
    public void setProtPrivate(boolean v) { this.protPrivate = v; }

    public TlsSupport dataTls() { return protPrivate ? tls : null; }

    public long consumeRestartOffset() {
        long v = restartOffset;
        restartOffset = 0;
        return v;
    }
    public void setRestartOffset(long v) { this.restartOffset = v; }

    public Path getRenameFrom() { return renameFrom; }
    public void setRenameFrom(Path p) { this.renameFrom = p; }
    public void setPathResolver(PathResolver r) { this.pathResolver = r; }
    public Path getPersonalHome() { return personalHome; }
    public void setPersonalHome(Path p) { this.personalHome = p; }


    public AclService acl() { return acl; }

    public String aclPath(Path real) { return rootResolver.toVirtualPath(real); }

    public RbacService rbac() { return rbac; }
    public ScanService scan() { return scan; }

    public FileStore store() { return store; }
    public AuditLog auditLog() { return audit; }
    public void setGrants(RbacService.Grants g) { this.grants = g; }
    public RbacService.Grants grants() { return grants; }

    public boolean hasGlobalPerm(String permission) {
        return grants != null && grants.has(permission, "/");
    }

    public boolean canManage(Path real) {
        String key = aclPath(real);
        return (grants != null && grants.has(RbacService.FILE_MANAGE, key)) || breakglass(key);
    }

    public boolean can(Path real, Perm need) {
        String rbacPerm = switch (need) {
            case READ -> "file:list";
            case DOWNLOAD -> "file:download";
            case WRITE -> "file:upload";
        };
        return canDo(rbacPerm, real, need);
    }

    public boolean canDo(String rbacPerm, Path real, Perm need) {
        if (user == null) {
            return false;
        }
        String key = aclPath(real);
        if (need == Perm.WRITE && isSharedTopLevel(key)) {
            return breakglass(key);
        }
        if (grants != null && grants.has(rbacPerm, key)
                && (grants.has(RbacService.FILE_MANAGE, key) || acl.allows(user, key, need))) {
            return true;
        }

        if (need == Perm.READ && grants != null && grants.hasDescendant(rbacPerm, key)) {
            return true;
        }
        return breakglass(key);
    }

    private boolean isSharedTopLevel(String key) {
        boolean manager = grants != null && grants.has(RbacService.FILE_MANAGE, key);
        return personalHome != null && !manager && (key.equals("/") || key.equals(PERSONAL_HOMES));
    }

    public boolean canDelete(Path real) {
        if (canDo("file:delete", real, Perm.WRITE)) {
            return true;
        }
        String key = aclPath(real);
        return grants != null && grants.has("file:upload", key) && acl.isOwner(user, key);
    }

    public boolean canOverwrite(Path real) {
        return canDo("file:overwrite", real, Perm.WRITE) || ownsWithUpload(aclPath(real));
    }

    public boolean canMkdir(Path parent) {
        if (canDo("file:mkdir", parent, Perm.WRITE)) {
            return true;
        }
        String key = aclPath(parent);
        return !isSharedTopLevel(key) && !key.equals("/") && !key.equals(PERSONAL_HOMES) && ownsWithUpload(key);
    }

    private boolean ownsWithUpload(String key) {
        return user != null && grants != null && grants.has("file:upload", key) && acl.isOwner(user, key);
    }

    public boolean canShare(Path real) {
        String key = aclPath(real);
        if (grants != null && grants.has("file:share", key)
                && (grants.has(RbacService.FILE_MANAGE, key) || acl.isOwner(user, key))) {
            return true;
        }
        return breakglass(key);
    }

    private boolean breakglass(String key) {
        Long id = rbac.activeBreakglass(user.name(), key);
        if (id == null) {
            return false;
        }
        if (breakglassLogged.add(id)) {
            audit("BREAKGLASS_USE", "grant #" + id + " first access " + key, true);
        }
        return true;
    }

    public boolean isAuthenticated() {
        return state == SessionState.AUTHENTICATED
                || state == SessionState.DATA_READY
                || state == SessionState.TRANSFERRING;
    }

    public String sessionId() { return sessionId; }
    public Socket controlSocket() { return controlSocket; }
    public UserManager userManager() { return userManager; }
    public PathResolver pathResolver() { return pathResolver; }
    public Config config() { return config; }

    public SessionState getState() { return state; }
    public void setState(SessionState state) { this.state = state; }

    public String getPendingUsername() { return pendingUsername; }
    public void setPendingUsername(String pendingUsername) { this.pendingUsername = pendingUsername; }

    public User getUser() { return user; }
    public void setUser(User user) {
        this.user = user;
        if (sessions != null && user != null) {
            sessions.setUsername(sessionId, user.name());
        }
    }

    public Path getCurrentDir() { return currentDir; }
    public void setCurrentDir(Path currentDir) { this.currentDir = currentDir; }

    public TransferType getType() { return type; }
    public void setType(TransferType type) { this.type = type; }

    public DataConnection getDataConnection() { return dataConnection; }
    public void setDataConnection(DataConnection dataConnection) { this.dataConnection = dataConnection; }

    public int getFailedLoginCount() { return failedLoginCount; }
    public void incrementFailedLoginCount() { failedLoginCount++; }
    public void resetFailedLoginCount() { failedLoginCount = 0; }
}
