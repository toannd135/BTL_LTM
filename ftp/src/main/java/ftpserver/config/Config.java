package ftpserver.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

public class Config {

    private final int controlPort;
    private final Path rootDir;
    private final int dataPortMin;
    private final int dataPortMax;
    private final int idleTimeoutSeconds;
    private final String dbUrl;
    private final String dbUser;
    private final String dbPassword;
    private final String pasvAddress;
    private final Path tlsKeystore;
    private final String tlsKeystorePassword;
    private final boolean tlsRequired;
    private final Path auditLog;
    private final List<String> scanCommand;
    private final boolean scanEnforce;
    private final S3Settings s3;
    private final String scanClamd;
    private final long scanMaxBytes;
    private final Path quarantineDir;
    private final String s3QuarantineBucket;
    private final int scanRescanDays;

    public static final long DEFAULT_SCAN_MAX_BYTES = 524_288_000L;

    public static final int DEFAULT_SCAN_RESCAN_DAYS = 7;

    public record S3Settings(String endpoint, String region, String accessKey, String secretKey, String bucket, String prefix) {}

    private Config(int controlPort, Path rootDir, int dataPortMin, int dataPortMax,
                   int idleTimeoutSeconds, String dbUrl, String dbUser, String dbPassword, String pasvAddress,
                   Path tlsKeystore, String tlsKeystorePassword, boolean tlsRequired, Path auditLog,
                   List<String> scanCommand, boolean scanEnforce, S3Settings s3, String scanClamd,
                   long scanMaxBytes, Path quarantineDir, String s3QuarantineBucket, int scanRescanDays) {
        this.controlPort = controlPort;
        this.rootDir = rootDir;
        this.dataPortMin = dataPortMin;
        this.dataPortMax = dataPortMax;
        this.idleTimeoutSeconds = idleTimeoutSeconds;
        this.dbUrl = dbUrl;
        this.dbUser = dbUser;
        this.dbPassword = dbPassword;
        this.pasvAddress = pasvAddress;
        this.tlsKeystore = tlsKeystore;
        this.tlsKeystorePassword = tlsKeystorePassword;
        this.tlsRequired = tlsRequired;
        this.auditLog = auditLog;
        this.scanCommand = scanCommand;
        this.scanEnforce = scanEnforce;
        this.s3 = s3;
        this.scanClamd = scanClamd;
        this.scanMaxBytes = scanMaxBytes;
        this.quarantineDir = quarantineDir;
        this.s3QuarantineBucket = s3QuarantineBucket;
        this.scanRescanDays = scanRescanDays;
    }

    public int controlPort() { return controlPort; }
    public Path rootDir() { return rootDir; }
    public int dataPortMin() { return dataPortMin; }
    public int dataPortMax() { return dataPortMax; }
    public int idleTimeoutSeconds() { return idleTimeoutSeconds; }
    public String dbUrl() { return dbUrl; }
    public String dbUser() { return dbUser; }
    public String dbPassword() { return dbPassword; }
    public String pasvAddress() { return pasvAddress; }
    public Path tlsKeystore() { return tlsKeystore; }
    public String tlsKeystorePassword() { return tlsKeystorePassword; }
    public boolean tlsEnabled() { return tlsKeystore != null; }
    public boolean tlsRequired() { return tlsRequired; }
    public Path auditLog() { return auditLog; }
    public List<String> scanCommand() { return scanCommand; }
    public boolean scanEnforce() { return scanEnforce; }
    public S3Settings s3() { return s3; }
    public String scanClamd() { return scanClamd; }
    public boolean s3Enabled() { return s3 != null; }
    public long scanMaxBytes() { return scanEnforce ? scanMaxBytes : 0; }
    public Path quarantineDir() { return quarantineDir; }
    public String s3QuarantineBucket() { return s3QuarantineBucket; }
    public int scanRescanDays() { return scanRescanDays; }

    public static Config load(Path confFile) throws IOException {
        if (!Files.exists(confFile)) {
            throw new IllegalArgumentException("Config file not found: " + confFile);
        }
        Properties props = new Properties();
        try (var in = Files.newInputStream(confFile)) {
            props.load(in);
        }

        int controlPort = requireInt(props, "control.port");
        String storage = envOr("FTP_STORAGE", props.getProperty("storage.type", "local")).trim().toLowerCase();
        if (!storage.equals("local") && !storage.equals("s3")) {
            throw new IllegalArgumentException("storage.type must be 'local' or 's3', got: " + storage);
        }
        Path rootDir;
        S3Settings s3 = null;
        if (storage.equals("s3")) {
            rootDir = Path.of("/");
            s3 = loadS3Settings(props);
        } else {
            String rootDirStr = requireString(props, "root.dir");
            rootDir = Path.of(rootDirStr);
            if (!Files.isDirectory(rootDir)) {
                Files.createDirectories(rootDir);
            }
        }
        int dataPortMin = requireInt(props, "data.port.min");
        int dataPortMax = requireInt(props, "data.port.max");
        int idleTimeoutSeconds = props.containsKey("idle.timeout.seconds")
                ? Integer.parseInt(props.getProperty("idle.timeout.seconds").trim())
                : 300;

        String dbUrl = envOr("FTP_DB_URL", optional(props, "db.url"));
        if (dbUrl == null) {
            throw new IllegalArgumentException("Missing required config: db.url (or env FTP_DB_URL)");
        }
        if (!dbUrl.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("db.url must be a PostgreSQL JDBC URL (jdbc:postgresql://host:port/db): " + dbUrl);
        }
        String dbUser = envOr("FTP_DB_USER", optional(props, "db.user"));
        String dbPassword = envOr("FTP_DB_PASSWORD", optional(props, "db.password"));
        String pasvAddress = optional(props, "pasv.address");
        String keystore = envOr("FTP_TLS_KEYSTORE", optional(props, "tls.keystore"));
        String keystorePassword = envOr("FTP_TLS_KEYSTORE_PASSWORD", optional(props, "tls.keystore.password"));
        boolean tlsRequired = Boolean.parseBoolean(props.getProperty("tls.required", "false").trim());
        Path tlsKeystore = validateTls(keystore, keystorePassword, tlsRequired);
        Path auditLog = Path.of(props.getProperty("audit.log", "./logs/audit.log").trim());

        String scanCmd = envOr("FTP_SCAN_COMMAND", optional(props, "scan.command"));
        List<String> scanCommand = scanCmd == null ? List.of() : Arrays.asList(scanCmd.trim().split("\\s+"));
        boolean scanEnforce = Boolean.parseBoolean(envOr("FTP_SCAN_ENFORCE", props.getProperty("scan.enforce", "false")).trim());
        String scanClamd = envOr("FTP_CLAMD", optional(props, "scan.clamd"));
        if (scanEnforce && scanCommand.isEmpty() && scanClamd == null) {
            throw new IllegalArgumentException("scan.enforce=true needs scan.command or scan.clamd (otherwise no file would ever be downloadable)");
        }

        long scanMaxBytes = parseMaxBytes(envOr("FTP_SCAN_MAX_BYTES",
                props.getProperty("scan.max_bytes", String.valueOf(DEFAULT_SCAN_MAX_BYTES))));
        String quarantine = envOr("FTP_QUARANTINE", optional(props, "quarantine.dir"));
        Path quarantineDir = quarantine == null ? null : Path.of(quarantine.trim());
        String s3QuarantineBucket = s3 == null ? null
                : envOr("FTP_S3_QUARANTINE_BUCKET", props.getProperty("s3.quarantine.bucket", s3.bucket() + "-quarantine")).trim();
        int scanRescanDays = (int) parseNonNegative("scan.rescan_days", envOr("FTP_SCAN_RESCAN_DAYS",
                props.getProperty("scan.rescan_days", String.valueOf(DEFAULT_SCAN_RESCAN_DAYS))));

        return new Config(controlPort, rootDir, dataPortMin, dataPortMax, idleTimeoutSeconds,
                dbUrl, dbUser, dbPassword, pasvAddress, tlsKeystore, keystorePassword, tlsRequired, auditLog,
                scanCommand, scanEnforce, s3, scanClamd, scanMaxBytes, quarantineDir, s3QuarantineBucket, scanRescanDays);
    }

    private static long parseMaxBytes(String v) {
        return parseNonNegative("scan.max_bytes", v);
    }

    private static long parseNonNegative(String key, String v) {
        try {
            long n = Long.parseLong(v.trim());
            if (n < 0) {
                throw new NumberFormatException();
            }
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be an integer >= 0, got: " + v);
        }
    }

    private static S3Settings loadS3Settings(Properties props) {
        String endpoint = envOr("FTP_S3_ENDPOINT", optional(props, "s3.endpoint"));
        String accessKey = envOr("FTP_S3_ACCESS_KEY", optional(props, "s3.access.key"));
        String secretKey = envOr("FTP_S3_SECRET_KEY", optional(props, "s3.secret.key"));
        if (endpoint == null || accessKey == null || secretKey == null) {
            throw new IllegalArgumentException(
                    "storage.type=s3 needs s3.endpoint (FTP_S3_ENDPOINT), FTP_S3_ACCESS_KEY and FTP_S3_SECRET_KEY");
        }
        return new S3Settings(endpoint,
                envOr("FTP_S3_REGION", props.getProperty("s3.region", "us-east-1")).trim(),
                accessKey, secretKey,
                envOr("FTP_S3_BUCKET", props.getProperty("s3.bucket", "ftp-files")).trim(),
                envOr("FTP_S3_PREFIX", props.getProperty("s3.prefix", "")).trim());
    }

    private static Path validateTls(String keystore, String keystorePassword, boolean tlsRequired) {
        if (keystore == null) {
            if (tlsRequired) {
                throw new IllegalArgumentException("tls.required=true needs tls.keystore");
            }
            return null;
        }
        Path tlsKeystore = Path.of(keystore);
        if (!Files.isRegularFile(tlsKeystore)) {
            throw new IllegalArgumentException("tls.keystore not found: " + tlsKeystore);
        }
        if (keystorePassword == null) {
            throw new IllegalArgumentException("Missing TLS keystore password (env FTP_TLS_KEYSTORE_PASSWORD)");
        }
        return tlsKeystore;
    }

    private static String optional(Properties props, String key) {
        String v = props.getProperty(key);
        return (v == null || v.isBlank()) ? null : v.trim();
    }

    private static String envOr(String envName, String fallback) {
        String v = System.getenv(envName);
        return (v == null || v.isBlank()) ? fallback : v;
    }

    private static String requireString(Properties props, String key) {
        String v = props.getProperty(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing required config field: " + key);
        }
        return v;
    }

    private static int requireInt(Properties props, String key) {
        String v = requireString(props, key);
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Config field " + key + " must be an integer, got: " + v);
        }
    }
}
