package ma.bankdirect.db;

import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.Locale;
import ma.bankdirect.auth.AuthService;
import ma.bankdirect.config.AppConfig;
import ma.bankdirect.security.PasswordHasher;

/**
 * Ensures the target database, schema tables, demo banking records, and default users
 * exist at backend startup without overwriting existing secured users or data.
 */
public final class DatabaseBootstrap {
    public static final String DEFAULT_DEMO_USER = "demo";
    public static final String DEFAULT_DEMO_PASSWORD = "SmartBankDemo2026!";
    public static final String DEFAULT_KARIM_USER = "karim";
    public static final String DEFAULT_KARIM_PASSWORD = "KarimDemo2026!";

    @FunctionalInterface
    public interface Connections {
        Connection open() throws SQLException;
    }

    private DatabaseBootstrap() {}

    /**
     * Connects to the configured database (creating it if missing), applies additive schema
     * migrations, seeds baseline banking data when empty, and ensures default demo users exist.
     */
    public static void ensureReady() {
        String url = AppConfig.get("db.url");
        String user = AppConfig.get("db.user");
        String password = AppConfig.get("db.password");

        try (Connection c = connectWithPromptIfNeeded(url, user, password)) {
            bootstrapSchemaAndUsers(c);
            verifyTables(c);
        } catch (SQLException e) {
            reportFailureAndExit(e, AppConfig.get("db.url"), AppConfig.get("db.user"));
        } catch (Exception e) {
            System.err.println("Database bootstrap failed: " + e.getMessage());
            System.exit(1);
        }
    }

    private static Connection connectWithPromptIfNeeded(String initialUrl, String initialUser, String initialPassword)
            throws SQLException {
        String url = initialUrl;
        String user = initialUser;
        String password = initialPassword;
        Console console = System.console();

        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Connection c = openOrCreateDatabase(url, user, password);
                System.setProperty("smartbank.db.url", url);
                System.setProperty("smartbank.db.user", user == null ? "" : user);
                System.setProperty("smartbank.db.password", password == null ? "" : password);
                return c;
            } catch (SQLException e) {
                if (console == null || !isRecoverableConnectionError(e) || attempt == 2) {
                    throw e;
                }
                String currentHost = extractHostPort(url);
                String currentUser = (user == null || user.isBlank()) ? "root" : user;
                System.out.println();
                System.out.println("Connexion MySQL requise (" + e.getMessage() + ")");

                String hostInput = console.readLine("Host MySQL [%s] : ", currentHost);
                if (hostInput != null && !hostInput.isBlank()) {
                    url = replaceHostPort(url, hostInput.trim());
                }

                String userInput = console.readLine("Utilisateur MySQL [%s] : ", currentUser);
                user = (userInput == null || userInput.isBlank()) ? currentUser : userInput.trim();

                char[] passChars = console.readPassword("Mot de passe MySQL : ");
                password = passChars == null ? "" : new String(passChars);
            }
        }
        throw new SQLException("Unable to establish MySQL connection.");
    }

    static Connection openOrCreateDatabase(String url, String user, String password) throws SQLException {
        try {
            return DriverManager.getConnection(url, user, password);
        } catch (SQLException e) {
            if (!isUnknownDatabase(e)) {
                throw e;
            }
            DbTarget target = parseDbTarget(url);
            if (target == null) {
                throw e;
            }
            try (Connection serverConn = DriverManager.getConnection(target.serverUrl(), user, password);
                 Statement s = serverConn.createStatement()) {
                s.executeUpdate("CREATE DATABASE IF NOT EXISTS `" + target.database()
                        + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                System.out.println("Database '" + target.database() + "' created automatically.");
            }
            return DriverManager.getConnection(url, user, password);
        }
    }

    /** Applies schema, seed data (if empty), and default users on an already-open connection. */
    public static void bootstrapSchemaAndUsers(Connection c) throws Exception {
        try {
            runSqlScript(c, "/sql/schema.sql");
            AuthSchema.migrate(c);
            ProductsSchema.migrate(c);
        } catch (SQLException ddlError) {
            if (!isPrivilegeError(ddlError) || !coreTablesExist(c)) {
                throw ddlError;
            }
            // Restricted runtime accounts (e.g., smartbank_app) lack DDL grants but tables already exist.
        }

        if (!hasAnyCustomer(c)) {
            runSqlScript(c, "/sql/seed.sql");
        }
        ensureCustomerExists(c);
        ensureDefaultUsers(c);
    }

    static void ensureDefaultUsers(Connection c) throws SQLException {
        long customerId = firstCustomerId(c);
        PasswordHasher hasher = new PasswordHasher();

        ensureUser(c, DEFAULT_DEMO_USER, DEFAULT_DEMO_PASSWORD, false, customerId, hasher);

        String configuredKarim = AppConfig.get("demo.password");
        String karimPassword;
        if (configuredKarim != null && !configuredKarim.isBlank()) {
            AuthService.policy(configuredKarim);
            karimPassword = configuredKarim;
        } else {
            karimPassword = DEFAULT_KARIM_PASSWORD;
        }
        ensureUser(c, DEFAULT_KARIM_USER, karimPassword, true, customerId, hasher);
    }

    private static void ensureUser(Connection c, String username, String rawPassword,
                                   boolean mustChangePassword, long customerId,
                                   PasswordHasher hasher) throws SQLException {
        try (PreparedStatement query = c.prepareStatement("SELECT id, password_hash FROM users WHERE username=?")) {
            query.setString(1, username);
            try (ResultSet r = query.executeQuery()) {
                if (r.next()) {
                    String existingHash = r.getString("password_hash");
                    if (existingHash != null && existingHash.startsWith("pbkdf2-sha256$")) {
                        return;
                    }
                    String hash = hasher.hash(rawPassword);
                    try (PreparedStatement upd = c.prepareStatement(
                            "UPDATE users SET password_hash=?, must_change_password=?, failed_attempts=0, locked_until=NULL WHERE id=?")) {
                        upd.setString(1, hash);
                        upd.setBoolean(2, mustChangePassword);
                        upd.setLong(3, r.getLong("id"));
                        upd.executeUpdate();
                    }
                    System.out.println("Secured legacy user '" + username + "' automatically.");
                    return;
                }
            }
        }

        String hash = hasher.hash(rawPassword);
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO users(username, password_hash, role, status, failed_attempts, customer_id, must_change_password) "
                        + "VALUES (?, ?, 'CUSTOMER', 'ACTIVE', 0, ?, ?)")) {
            insert.setString(1, username);
            insert.setString(2, hash);
            insert.setLong(3, customerId);
            insert.setBoolean(4, mustChangePassword);
            insert.executeUpdate();
            System.out.println("Default user '" + username + "' integrated automatically.");
        }
    }

    private static boolean hasAnyCustomer(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT COUNT(*) FROM customers")) {
            return r.next() && r.getInt(1) > 0;
        }
    }

    private static void ensureCustomerExists(Connection c) throws SQLException {
        if (hasAnyCustomer(c)) {
            return;
        }
        try (Statement s = c.createStatement()) {
            s.executeUpdate("INSERT INTO advisors (id, full_name, phone, email) "
                    + "VALUES (1, 'Mme Malika Ezzakri', '+212 522-001122', 'm.ezzakri@bmcedirect.ma') "
                    + "ON DUPLICATE KEY UPDATE id=id");
            s.executeUpdate("INSERT INTO customers (id, first_name, last_name, cin, email, phone, address, advisor_id) "
                    + "VALUES (1, 'Karim', 'Alami', 'BE123456', 'karim.alami@email.ma', '0661001122', 'Casablanca, Bd d''Anfa', 1)");
        }
    }

    private static long firstCustomerId(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT id FROM customers ORDER BY id LIMIT 1")) {
            if (r.next()) {
                return r.getLong(1);
            }
        }
        throw new SQLException("No customer row available for user provisioning");
    }

    private static boolean coreTablesExist(Connection c) {
        try {
            verifyTables(c);
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    static void verifyTables(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.executeQuery("SELECT id,username,password_hash,role,status,failed_attempts,customer_id,locked_until,must_change_password FROM users LIMIT 0").close();
            s.executeQuery("SELECT id,first_name,last_name,email FROM customers LIMIT 0").close();
            s.executeQuery("SELECT token_hash FROM auth_sessions LIMIT 0").close();
            s.executeQuery("SELECT id FROM auth_events LIMIT 0").close();
            s.executeQuery("SELECT id,customer_id,balance,status FROM accounts LIMIT 0").close();
            s.executeQuery("SELECT id,account_id FROM transactions LIMIT 0").close();
            s.executeQuery("SELECT id FROM product_cards LIMIT 0").close();
        }
    }

    public static void runSqlScript(Connection c, String path) throws Exception {
        try (var in = DatabaseBootstrap.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing SQL resource: " + path);
            }
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("(?m)^\\s*--.*$", "");
            for (String part : sql.split(";")) {
                String statement = part.trim();
                String upper = statement.toUpperCase(Locale.ROOT);
                if (statement.isEmpty() || upper.startsWith("CREATE DATABASE") || upper.startsWith("USE ")) {
                    continue;
                }
                try (Statement s = c.createStatement()) {
                    s.execute(statement);
                }
            }
        }
    }

    record DbTarget(String serverUrl, String database) {}

    static DbTarget parseDbTarget(String url) {
        if (url == null) return null;
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return null;
        int queryIdx = url.indexOf('?', schemeEnd + 3);
        String basePart = queryIdx < 0 ? url : url.substring(0, queryIdx);
        String queryPart = queryIdx < 0 ? "" : url.substring(queryIdx);
        int slash = basePart.indexOf('/', schemeEnd + 3);
        if (slash < 0 || slash >= basePart.length() - 1) return null;
        String database = basePart.substring(slash + 1);
        if (!database.matches("[a-zA-Z0-9_]{1,64}")) return null;
        String serverUrl = basePart.substring(0, slash + 1) + queryPart;
        return new DbTarget(serverUrl, database);
    }

    static String extractHostPort(String url) {
        if (url == null) return "127.0.0.1:3306";
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return "127.0.0.1:3306";
        int start = schemeEnd + 3;
        int slash = url.indexOf('/', start);
        int end = slash < 0 ? url.length() : slash;
        return url.substring(start, end);
    }

    static String replaceHostPort(String url, String newHostPort) {
        if (url == null || newHostPort == null || newHostPort.isBlank()) return url;
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return url;
        int start = schemeEnd + 3;
        int slash = url.indexOf('/', start);
        int end = slash < 0 ? url.length() : slash;
        String normalized = newHostPort.contains(":") ? newHostPort : newHostPort + ":3306";
        return url.substring(0, start) + normalized + url.substring(end);
    }

    private static boolean isRecoverableConnectionError(SQLException e) {
        String state = e.getSQLState();
        int code = e.getErrorCode();
        return "28000".equals(state) || code == 1045
                || "08S01".equals(state) || "08001".equals(state)
                || ("42000".equals(state) && code == 1044);
    }

    private static boolean isUnknownDatabase(SQLException e) {
        return e.getErrorCode() == 1049
                || ("42000".equals(e.getSQLState()) && e.getMessage() != null
                        && e.getMessage().toLowerCase(Locale.ROOT).contains("unknown database"));
    }

    private static boolean isPrivilegeError(SQLException e) {
        return "42000".equals(e.getSQLState()) && (e.getErrorCode() == 1142 || e.getErrorCode() == 1044);
    }

    private static void reportFailureAndExit(SQLException e, String url, String user) {
        String state = e.getSQLState();
        int code = e.getErrorCode();
        System.err.println("Database preflight check failed (SQL state: " + state + ", error code: " + code + ").");
        if ("28000".equals(state) || code == 1045) {
            System.err.println("Cause: MySQL access denied for db.user='" + user
                    + "'. Check app.properties, set SMARTBANK_DB_USER / SMARTBANK_DB_PASSWORD, or launch in an interactive terminal.");
        } else if ("42S02".equals(state) || "42S22".equals(state) || code == 1146 || code == 1054) {
            System.err.println("Cause: Missing table or column in database. Run: .\\scripts\\run-backend.cmd -Action migrate");
        } else if ("42000".equals(state) && code == 1049) {
            System.err.println("Cause: Database missing and automatic creation failed for db.user='" + user
                    + "'. Create the database manually or grant CREATE privilege.");
        } else if (isPrivilegeError(e)) {
            System.err.println("Cause: Insufficient MySQL privileges for db.user='" + user
                    + "'. Run database-admin.cmd -Action provision / grant-transactions / menu-grant, or use a privileged local user.");
        } else {
            System.err.println("Cause: Cannot reach or query MySQL at db.url='" + url + "'. Ensure MySQL is running.");
        }
        System.exit(1);
    }
}
