package ftpserver.acl;


public enum Perm {
    READ,
    DOWNLOAD,
    WRITE;

    public boolean covers(Perm need) {
        return ordinal() >= need.ordinal();
    }

    public static Perm parse(String s) {
        if (s == null) {
            return null;
        }
        try {
            return valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
