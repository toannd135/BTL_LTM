package ftpclient.net;

public record RemoteFile(String name, long size, String modified, boolean directory,
                         String permissions, String owner, String group) {

    public RemoteFile(String name, long size, String modified, boolean directory) {
        this(name, size, modified, directory, "", "", "");
    }

    @Override
    public String toString() {
        return name;
    }
}
