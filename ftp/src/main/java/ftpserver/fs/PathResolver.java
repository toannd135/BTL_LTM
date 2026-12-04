package ftpserver.fs;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

public class PathResolver {

    private final Path rootDir;
    private final boolean virtual;

    public PathResolver(Path rootDir) throws IOException {
        this.rootDir = rootDir.toRealPath();
        this.virtual = false;
    }

    private PathResolver(Path rootDir, boolean virtual) {
        this.rootDir = rootDir.normalize();
        this.virtual = virtual;
    }

    public static PathResolver virtual(Path rootDir) {
        return new PathResolver(rootDir, true);
    }

    public PathResolver child(Path home) throws IOException {
        return virtual ? virtual(home) : new PathResolver(home);
    }

    public Path rootDir() {
        return rootDir;
    }

    public Path resolve(Path currentDir, String userInput) {
        String input = (userInput == null || userInput.isBlank()) ? "." : userInput.replace('\\', '/');
        Path base = currentDir;
        if (input.startsWith("/")) {
            base = rootDir;
            input = input.replaceFirst("^/+", "");
            if (input.isEmpty()) {
                input = ".";
            }
        }
        Path candidate = base.resolve(input).normalize();
        if (!candidate.startsWith(rootDir)) {
            throw new SecurityException("Path traversal attempt: " + userInput);
        }
        return candidate;
    }

    public String toVirtualPath(Path real) {
        Path relative = rootDir.relativize(real);
        String slashed = relative.toString().replace(File.separatorChar, '/');
        return slashed.isEmpty() ? "/" : "/" + slashed;
    }
}
