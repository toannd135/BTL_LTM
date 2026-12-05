package ftpserver.command;

import ftpserver.core.ClientSession;
import ftpserver.core.CommandHandler;
import ftpserver.core.FtpReply;
import ftpserver.core.SessionState;

import java.io.IOException;

public final class AuthCommandHandler implements CommandHandler {

    @Override public boolean requiresAuth()  { return false; }
    @Override public boolean requiresWrite() { return false; }

    @Override
    public void handle(ClientSession session, String arg) {
        String mechanism = arg == null ? "" : arg.trim().toUpperCase();
        if (!mechanism.equals("TLS") && !mechanism.equals("TLS-C")) {
            session.reply(FtpReply.PARAM_NOT_IMPLEMENTED, "Only AUTH TLS is supported");
            return;
        }
        if (!session.tlsAvailable()) {
            session.reply(FtpReply.COMMAND_NOT_IMPLEMENTED, "TLS is not configured on this server");
            return;
        }
        if (session.isTlsActive()) {
            session.reply(FtpReply.BAD_SEQUENCE, "TLS already active");
            return;
        }
        try {
            session.upgradeToTls();
        } catch (IOException e) {
            session.audit("AUTH_TLS", "handshake failed: " + e.getMessage(), false);
            session.setState(SessionState.CLOSED);
        }
    }
}
