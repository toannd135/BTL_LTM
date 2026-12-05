package ftpserver.command;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

import ftpserver.acl.Perm;
import ftpserver.core.ClientSession;
import ftpserver.fs.FileStore;
import ftpserver.fs.FileStore.FileInfo;

final class ListingFormatter {

    private static final String LIST_DATE_PATTERN = "MMM dd HH:mm";
    private static final String DIR_PERMISSIONS = "drwxr-xr-x";
    private static final String FILE_PERMISSIONS = "-rw-r--r--";
    private static final String NO_OWNER = "-";

    private ListingFormatter() {}

    static Path targetDir(ClientSession session, String arg) {
        String path = arg == null ? "" : arg.trim();
        if (path.startsWith("-")) {
            int space = path.indexOf(' ');
            path = space < 0 ? "" : path.substring(space + 1).trim();
        }
        try {
            Path dir = path.isEmpty() ? session.getCurrentDir()
                    : session.pathResolver().resolve(session.getCurrentDir(), path);
            boolean ok = session.store().isDirectory(dir) && session.can(dir, Perm.READ);
            return ok ? dir : null;
        } catch (SecurityException e) {
            return null;
        }
    }

    static void writeListing(FileStore store, Path dir, Socket dataSocket, boolean longFormat,
                             Predicate<Path> visible, Function<Path, String> ownerOf) throws IOException {
        List<FileInfo> entries = store.list(dir).stream()
                .filter(entry -> visible.test(dir.resolve(entry.name())))
                .sorted(Comparator.comparing(FileInfo::name))
                .toList();
        StringBuilder listing = new StringBuilder();
        for (FileInfo entry : entries) {
            listing.append(longFormat
                    ? formatLongLine(entry, ownerName(ownerOf, dir.resolve(entry.name())))
                    : entry.name());
            listing.append("\r\n");
        }
        try (OutputStream out = dataSocket.getOutputStream()) {
            out.write(listing.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
    }

    private static String ownerName(Function<Path, String> ownerOf, Path path) {
        String owner = ownerOf == null ? null : ownerOf.apply(path);
        return owner == null || owner.isBlank() ? NO_OWNER : owner.replaceAll("\\s+", "_");
    }

    private static String formatLongLine(FileInfo entry, String owner) {
        String date = DateTimeFormatter.ofPattern(LIST_DATE_PATTERN)
                .format(entry.modified().atZone(ZoneId.systemDefault()));
        String perm = entry.directory() ? DIR_PERMISSIONS : FILE_PERMISSIONS;
        return String.format("%s 1 %s group %10d %s %s",
                perm, owner, entry.directory() ? 0 : entry.size(), date, entry.name());
    }
}
