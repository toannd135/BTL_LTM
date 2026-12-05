package ftpserver.command;

import java.io.IOException;
import java.nio.file.Path;

import ftpserver.core.ClientSession;
import ftpserver.core.CommandHandler;
import ftpserver.core.FtpReply;

public final class MkdCommandHandler implements CommandHandler {

    @Override public boolean requiresAuth()  { return true; }
    @Override public boolean requiresWrite() { return true; }

    @Override
    public void handle(ClientSession session, String arg) {
        if (arg == null || arg.isBlank()) {
            session.reply(FtpReply.SYNTAX_ERROR_PARAMS, "Missing directory name");
            return;
        }
        try {
            Path target = session.pathResolver().resolve(session.getCurrentDir(), arg);
            if (session.store().exists(target)) {
                session.reply(FtpReply.FILE_UNAVAILABLE, "Directory already exists");
                return;
            }
            if (target.getParent() == null || !session.canMkdir(target.getParent())) {
                session.reply(FtpReply.FILE_UNAVAILABLE, "Permission denied: creating folders needs file:mkdir");
                session.audit("MKDIR", session.pathResolver().toVirtualPath(target) + " (denied: no mkdir permission)", false);
                return;
            }
            session.store().mkdir(target);
            session.acl().recordOwner(session.aclPath(target), session.getUser().name());
            session.reply(FtpReply.DIR_ACTION_OK, "\"" + session.pathResolver().toVirtualPath(target) + "\" created");
            session.audit("MKDIR", session.pathResolver().toVirtualPath(target), true);
        } catch (SecurityException e) {
            session.reply(FtpReply.FILE_UNAVAILABLE, "Permission denied");
        } catch (IOException e) {
            session.reply(FtpReply.LOCAL_ERROR, "Cannot create directory");
        }
    }
}
