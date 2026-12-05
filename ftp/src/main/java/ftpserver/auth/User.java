package ftpserver.auth;

public record User(String name, String passwordHash, boolean readOnly, String role, String home) {

    public User(String name, String passwordHash, boolean readOnly) {
        this(name, passwordHash, readOnly, readOnly ? "readonly" : "user", "/");
    }

    public boolean canWrite() {
        return !readOnly;
    }

    public boolean canDelete() {
        return !readOnly && role.equals("admin");
    }
}
