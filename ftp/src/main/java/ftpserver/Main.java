package ftpserver;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import ftpserver.acl.AclService;
import ftpserver.audit.AuditLog;
import ftpserver.auth.SeedAccounts;
import ftpserver.auth.UserManager;
import ftpserver.config.Config;
import ftpserver.core.CommandRegistrations;
import ftpserver.core.CommandRegistry;
import ftpserver.core.FtpServer;
import ftpserver.core.Services;
import ftpserver.core.SessionRegistry;
import ftpserver.db.Database;
import ftpserver.db.Migrator;
import ftpserver.fs.FileStore;
import ftpserver.fs.LocalFileStore;
import ftpserver.fs.PathResolver;
import ftpserver.fs.S3FileStore;
import ftpserver.rbac.RbacService;
import ftpserver.scan.ClamdClient;
import ftpserver.scan.ScanService;
import ftpserver.tls.TlsSupport;

public final class Main {

    private static final String VERSION = "ftpserver 1.0.0";
    private static final String DEFAULT_CONFIG_FILE = "ftpserver.conf";
    private static final int CLAMD_TIMEOUT_MS = 120_000;
    private static final long RESCAN_INITIAL_DELAY_MIN = 10;
    private static final int RESCAN_MAX_FILES = 2000;

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--version")) {
            System.out.println(VERSION);
            return;
        }

        Path confPath = args.length > 0 ? Path.of(args[0]) : Path.of(DEFAULT_CONFIG_FILE);
        Config config = loadConfigOrExit(confPath);
        if (config == null) {
            return;
        }

        Database database = openDatabase(config);
        warnDefaultPasswords(database);
        UserManager userManager = new UserManager(database);
        FileStore store = createFileStore(config);
        PathResolver pathResolver = createPathResolver(config);
        System.out.println("Storage: " + store.describe());

        CommandRegistry registry = new CommandRegistry();
        CommandRegistrations.registerAll(registry);

        TlsSupport tls = config.tlsEnabled()
                ? new TlsSupport(config.tlsKeystore(), config.tlsKeystorePassword())
                : null;
        AuditLog audit = new AuditLog(config.auditLog(), database);

        ScanService scan = scanService(config, database);
        scan.setAuditLog(audit);
        FtpServer server = new FtpServer(config, userManager, pathResolver, registry, tls, audit,
                new Services(new AclService(database), new RbacService(database), scan, store,
                        new SessionRegistry(database)));
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
        scheduleRescan(config, scan, store, pathResolver);

        server.start();
    }

    private static Config loadConfigOrExit(Path confPath) throws IOException {
        try {
            return Config.load(confPath);
        } catch (IllegalArgumentException e) {
            System.err.println("Config Error: " + e.getMessage());
            System.exit(1);
            return null;
        }
    }

    private static Database openDatabase(Config config) throws SQLException, IOException {
        Database database = new Database(config.dbUrl(), config.dbUser(), config.dbPassword());
        int applied = new Migrator(database).migrate();
        String dbName = config.dbUrl().replaceAll("[?;].*$", "");
        System.out.println("Database PostgreSQL " + dbName + " ready (" + applied + " migration(s) applied)");
        return database;
    }

    private static FileStore createFileStore(Config config) {
        return config.s3Enabled()
                ? S3FileStore.connect(config.s3().endpoint(), config.s3().region(), config.s3().accessKey(),
                        config.s3().secretKey(), config.s3().bucket(), config.s3().prefix(), config.s3QuarantineBucket())
                : new LocalFileStore(config.rootDir(), config.quarantineDir());
    }

    private static PathResolver createPathResolver(Config config) throws IOException {
        return config.s3Enabled()
                ? PathResolver.virtual(config.rootDir())
                : new PathResolver(config.rootDir());
    }

    private static void scheduleRescan(Config config, ScanService scan, FileStore store, PathResolver resolver) {
        int days = config.scanRescanDays();
        if (days <= 0 || !scan.canPrescan()) {
            return;
        }
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "rescan");
            t.setDaemon(true);
            return t;
        });
        Function<String, Path> toStore = vpath -> {
            try {
                return resolver.resolve(resolver.rootDir(), vpath);
            } catch (SecurityException e) {
                return null;
            }
        };
        timer.scheduleAtFixedRate(() -> {
            try {
                int n = scan.rescanDue(store, toStore, days, RESCAN_MAX_FILES);
                System.out.println("Rescan: " + n + " file(s) (PENDING + CLEAN older than " + days + " days)");
            } catch (RuntimeException e) {
                System.err.println("Rescan failed: " + e.getMessage());
            }
        }, RESCAN_INITIAL_DELAY_MIN, TimeUnit.DAYS.toMinutes(1), TimeUnit.MINUTES);
        System.out.println("Rescan: every 24h, first in " + RESCAN_INITIAL_DELAY_MIN + " min, CLEAN older than " + days + " days");
    }

    private static ScanService scanService(Config config, Database database) {
        if (config.scanClamd() != null) {
            ClamdClient clamd = ClamdClient.parse(config.scanClamd(), CLAMD_TIMEOUT_MS);
            System.out.println("Scan: clamd " + clamd.describe() + (config.scanEnforce() ? " (enforce)" : ""));
            return new ScanService(database, clamd, config.scanEnforce());
        }
        return new ScanService(database, config.scanCommand(), config.scanEnforce());
    }

    private static void warnDefaultPasswords(Database database) throws SQLException {
        String seedPassword = System.getenv("FTP_SEED_PASSWORD");
        if (seedPassword != null && seedPassword.isBlank()) {
            seedPassword = null;
        }
        List<String> weak = SeedAccounts.harden(database, seedPassword);
        if (seedPassword != null) {
            System.out.println("Seed accounts: default passwords have been replaced with FTP_SEED_PASSWORD.");
        }
        if (!weak.isEmpty()) {
            System.err.println("WARNING: accounts " + weak + " are still using default passwords. Set FTP_SEED_PASSWORD (>= 8 characters) "
                    + "or change passwords via the web admin before deploying to production.");
        }
    }
}
