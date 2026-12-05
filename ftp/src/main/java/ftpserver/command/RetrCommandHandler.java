package ftpserver.command;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.file.Path;

import ftpserver.acl.Perm;
import ftpserver.core.ClientSession;
import ftpserver.core.CommandHandler;
import ftpserver.core.FtpReply;
import ftpserver.core.SessionState;

public final class RetrCommandHandler implements CommandHandler {

    private static final int DATA_CONNECT_TIMEOUT_MS = 10_000;
    private static final int BUFFER_SIZE = 8192;

    @Override public boolean requiresAuth()  { return true; }
    @Override public boolean requiresWrite() { return false; }

    @Override
    public void handle(ClientSession session, String arg) {
        if (arg == null || arg.isBlank()) {
            session.reply(FtpReply.SYNTAX_ERROR_PARAMS, "Missing file name");
            return;
        }
        Path target = resolveDownloadable(session, arg);
        if (target == null) {
            return;
        }
        if (session.getState() != SessionState.DATA_READY) {
            session.reply(FtpReply.CANT_OPEN_DATA_CONN, "Use PASV or PORT first");
            return;
        }
        long offset = session.consumeRestartOffset();
        try {
            if (offset > session.store().size(target)) {
                session.reply(FtpReply.FILE_UNAVAILABLE, "Invalid restart offset");
                return;
            }
        } catch (IOException | RuntimeException e) {
            session.reply(FtpReply.FILE_UNAVAILABLE, "File not found");
            return;
        }
        sendFile(session, target, offset);
    }

    private static Path resolveDownloadable(ClientSession session, String arg) {
        Path target;
        try {
            target = session.pathResolver().resolve(session.getCurrentDir(), arg);
        } catch (SecurityException e) {
            session.reply(FtpReply.FILE_UNAVAILABLE, "Permission denied");
            session.audit("DOWNLOAD", arg + " (path rejected)", false);
            return null;
        }
        if (!session.store().isFile(target) || !session.can(target, Perm.READ)) {
            session.reply(FtpReply.FILE_UNAVAILABLE, "File not found");
            return null;
        }
        if (!session.can(target, Perm.DOWNLOAD)) {
            session.reply(FtpReply.FILE_UNAVAILABLE, "Permission denied");
            session.audit("DOWNLOAD", arg + " (denied: no DOWNLOAD permission)", false);
            return null;
        }
        String blockReason = session.scan().blockReason(session.aclPath(target));
        if (blockReason != null) {
            session.reply(FtpReply.FILE_UNAVAILABLE, "File unavailable: " + blockReason);
            session.audit("DOWNLOAD", arg + " (blocked: " + blockReason + ")", false);
            return null;
        }
        return target;
    }

    private static void sendFile(ClientSession session, Path target, long offset) {
        session.reply(FtpReply.FILE_STATUS_OK_OPENING, "About to open data connection");
        long sent = 0;
        String virtualPath = session.pathResolver().toVirtualPath(target);
        try (Socket dataSocket = session.getDataConnection().establish(DATA_CONNECT_TIMEOUT_MS);
             InputStream in = session.store().read(target, offset);
             OutputStream out = dataSocket.getOutputStream()) {
            session.setState(SessionState.TRANSFERRING);
            byte[] buffer = new byte[BUFFER_SIZE];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                out.write(buffer, 0, bytesRead);
                sent += bytesRead;
            }
            out.flush();
        } catch (IOException | RuntimeException e) {
            session.reply(FtpReply.CONN_CLOSED_ABORTED, "Transfer aborted");
            session.audit("DOWNLOAD", virtualPath + " aborted after " + sent + " bytes", false);
            return;
        } finally {
            session.getDataConnection().close();
            session.setState(SessionState.AUTHENTICATED);
        }
        session.reply(FtpReply.CLOSING_DATA_CONN, "Closing data connection");
        session.audit("DOWNLOAD", virtualPath + " bytes=" + sent + (offset > 0 ? " mode=resume@" + offset : ""), true);
    }
}
