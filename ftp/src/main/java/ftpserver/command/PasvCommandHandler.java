package ftpserver.command;

import java.io.IOException;
import java.net.InetSocketAddress;

import ftpserver.core.ClientSession;
import ftpserver.core.CommandHandler;
import ftpserver.core.FtpReply;
import ftpserver.core.SessionState;
import ftpserver.data.DataConnection;

public final class PasvCommandHandler implements CommandHandler {

    private static final int PORT_BYTE_BASE = 256;

    @Override public boolean requiresAuth()  { return true; }
    @Override public boolean requiresWrite() { return false; }

    @Override
    public void handle(ClientSession session, String arg) {
        if (session.getDataConnection() != null) {
            session.getDataConnection().close();
        }
        DataConnection dataConnection = new DataConnection();
        dataConnection.setTls(session.dataTls());
        int port;
        try {
            port = dataConnection.openPassive(session.config().dataPortMin(), session.config().dataPortMax());
        } catch (IOException e) {
            session.reply(FtpReply.CANT_OPEN_DATA_CONN, "Cannot open data connection");
            return;
        }
        session.setDataConnection(dataConnection);
        session.setState(SessionState.DATA_READY);

        InetSocketAddress local = (InetSocketAddress) session.controlSocket().getLocalSocketAddress();
        String advertised = session.config().pasvAddress() != null
                ? session.config().pasvAddress()
                : local.getAddress().getHostAddress();
        String[] octets = advertised.split("\\.");
        int portHigh = port / PORT_BYTE_BASE;
        int portLow = port % PORT_BYTE_BASE;
        session.reply(FtpReply.ENTERING_PASSIVE, "Entering Passive Mode (" +
                octets[0] + "," + octets[1] + "," + octets[2] + "," + octets[3] + "," + portHigh + "," + portLow + ")");
    }
}
