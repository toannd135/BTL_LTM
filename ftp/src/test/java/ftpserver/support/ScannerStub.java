package ftpserver.support;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;

/** A real scanner subprocess with a chosen exit code, independent of shell availability. */
public final class ScannerStub {
    private ScannerStub() {
    }

    public static List<String> command(int exitCode) throws URISyntaxException {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
        String classes = Path.of(ScannerStub.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        return List.of(java, "-cp", classes, ScannerStub.class.getName(), Integer.toString(exitCode));
    }

    public static void main(String[] args) {
        System.exit(Integer.parseInt(args[0]));
    }
}
