package ftpclient.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

final class FileOpener {

    private FileOpener() {}

    static List<String> command(String osName, Path file) {
        String os = osName.toLowerCase(Locale.ROOT);
        String f = file.toAbsolutePath().toString();
        if (os.contains("win")) {
            return List.of("rundll32", "url.dll,FileProtocolHandler", f);
        }
        if (os.contains("mac")) {
            return List.of("open", f);
        }
        return List.of("xdg-open", f);
    }

    static void open(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("Không tìm thấy file: " + file);
        }
        new ProcessBuilder(command(System.getProperty("os.name"), file))
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }
}
