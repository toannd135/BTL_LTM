package ftpserver.command;

import java.io.IOException;
import java.nio.file.Path;

import ftpserver.acl.Perm;
import ftpserver.auth.User;
import ftpserver.core.ClientSession;
import ftpserver.core.CommandHandler;
import ftpserver.core.FtpReply;
import ftpserver.core.SessionState;
import ftpserver.fs.PathResolver;

public final class PassCommandHandler implements CommandHandler {

    private static final int MAX_FAILED_LOGINS = 3;
    private static final java.util.regex.Pattern SAFE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    @Override public boolean requiresAuth()  { return false; }
    @Override public boolean requiresWrite() { return false; }

    @Override
    public void handle(ClientSession session, String arg) {
        if (session.getState() != SessionState.WAIT_PASS) {
            session.reply(FtpReply.BAD_SEQUENCE, "Bad sequence of commands");
            return;
        }
        User user = session.userManager().authenticate(session.getPendingUsername(), arg);
        if (user != null) {
            loginSucceeded(session, user);
        } else {
            loginFailed(session);
        }
    }

    private static void loginSucceeded(ClientSession session, User user) {
        Path storageRoot = session.pathResolver().rootDir();
        PathResolver home;
        try {
            home = homeResolver(session, user);
        } catch (IOException | SecurityException e) {
            session.reply(FtpReply.NOT_LOGGED_IN, "Home directory unavailable");
            session.auditAs(user.name(), "LOGIN", "home directory '" + user.home() + "' unavailable", false);
            session.setState(SessionState.CONNECTED);
            return;
        }
        session.setUser(user);
        session.setGrants(session.rbac().load(user));
        session.setPathResolver(home);
        Path personal = personalHome(session, user, home);
        session.setPersonalHome(personal);
        session.setCurrentDir(personal != null ? personal : startDir(session, home, storageRoot));
        session.audit("LOGIN", "roles=" + session.grants().roles() + " home=" + user.home()
                + (session.isTlsActive() ? " tls=on" : " tls=off"), true);
        session.setState(SessionState.AUTHENTICATED);
        session.resetFailedLoginCount();
        session.reply(FtpReply.LOGGED_IN, "User logged in, proceed (roles: "
                + String.join(", ", session.grants().roles()) + ")");
    }

    private static void loginFailed(ClientSession session) {
        session.incrementFailedLoginCount();
        session.auditAs(session.getPendingUsername(), "LOGIN", "bad credentials (attempt "
                + session.getFailedLoginCount() + ")", false);
        if (session.getFailedLoginCount() >= MAX_FAILED_LOGINS) {
            session.reply(FtpReply.SERVICE_NOT_AVAILABLE, "Too many failed login attempts, closing control connection");
            session.setState(SessionState.CLOSED);
        } else {
            session.reply(FtpReply.NOT_LOGGED_IN, "Not logged in");
            session.setState(SessionState.CONNECTED);
        }
    }

    private static Path personalHome(ClientSession session, User user, PathResolver home) {
        if (!user.home().replaceFirst("^/+", "").isEmpty() || user.readOnly() || !SAFE_NAME.matcher(user.name()).matches()) {
            return null;
        }
        String key = ClientSession.PERSONAL_HOMES + "/" + user.name();
        if (!session.grants().has("file:upload", key)) {
            return null;
        }
        try {
            Path dir = home.resolve(home.rootDir(), key.substring(1));
            moveLegacyHome(session, user, home, dir);
            session.store().mkdirs(dir);
            session.acl().recordOwner(session.aclPath(dir), user.name());
            return dir;
        } catch (IOException | RuntimeException e) {
            System.err.println("Personal home " + key + " unavailable: " + e.getMessage());
            return null;
        }
    }

    private static Path startDir(ClientSession session, PathResolver home, Path storageRoot) {
        Path root = home.rootDir();
        if (session.can(root, Perm.READ)) {
            return root;
        }
        for (String scope : session.grants().scopesOf("file:list")) {
            Path dir = storageRoot.resolve(scope.replaceFirst("^/+", "")).normalize();
            if (dir.startsWith(root) && session.store().isDirectory(dir) && session.can(dir, Perm.READ)) {
                return dir;
            }
        }
        return root;
    }

    private static final Object LEGACY_MOVE_LOCK = new Object();

    private static void moveLegacyHome(ClientSession session, User user, PathResolver home, Path personalDir)
            throws IOException {
        if (user.name().equals(ClientSession.PERSONAL_HOMES.substring(1))) {
            return;
        }
        Path legacy = home.resolve(home.rootDir(), user.name());
        synchronized (LEGACY_MOVE_LOCK) {
            if (!session.store().isDirectory(legacy) || session.store().exists(personalDir)) {
                return;
            }
            session.store().mkdirs(personalDir.getParent());
            String from = session.aclPath(legacy);
            String to = session.aclPath(personalDir);
            session.store().move(legacy, personalDir);
            session.acl().moveTree(from, to);
            session.scan().moved(from, to);
            session.auditAs(user.name(), "RENAME", from + " -> " + to + " (legacy home moved)", true);
        }
    }

    private static PathResolver homeResolver(ClientSession session, User user) throws IOException {
        Path root = session.pathResolver().rootDir();
        String relativeHome = user.home().replaceFirst("^/+", "");
        Path home = root.resolve(relativeHome).normalize();
        if (!home.startsWith(root)) {
            throw new SecurityException("home escapes root: " + user.home());
        }
        session.store().mkdirs(home);
        return session.pathResolver().child(home);
    }
}
