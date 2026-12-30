package ma.bankdirect.db;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import java.time.Clock;
import java.util.UUID;
import ma.bankdirect.auth.AuthIdentity;
import ma.bankdirect.auth.AuthService;
import ma.bankdirect.security.PasswordHasher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatabaseBootstrapTest {
    private String url;

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url, "sa", "");
    }

    @BeforeEach
    void setUp() {
        url = "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
    }

    @AfterEach
    void tearDown() throws SQLException {
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("SHUTDOWN");
        }
    }

    @Test
    void parseDbTargetExtractsServerUrlAndDatabaseName() {
        var parsed = DatabaseBootstrap.parseDbTarget(
                "jdbc:mysql://127.0.0.1:3306/bankdirect?useUnicode=true&serverTimezone=UTC");
        assertNotNull(parsed);
        assertEquals("jdbc:mysql://127.0.0.1:3306/?useUnicode=true&serverTimezone=UTC", parsed.serverUrl());
        assertEquals("bankdirect", parsed.database());

        var noQuery = DatabaseBootstrap.parseDbTarget("jdbc:mysql://localhost:3306/mydb");
        assertNotNull(noQuery);
        assertEquals("jdbc:mysql://localhost:3306/", noQuery.serverUrl());
        assertEquals("mydb", noQuery.database());

        assertNull(DatabaseBootstrap.parseDbTarget("jdbc:mysql://127.0.0.1:3306/"));
        assertNull(DatabaseBootstrap.parseDbTarget("jdbc:mysql://127.0.0.1:3306/bad-name!"));

        String url = "jdbc:mysql://127.0.0.1:3306/bankdirect?serverTimezone=UTC";
        assertEquals("127.0.0.1:3306", DatabaseBootstrap.extractHostPort(url));
        assertEquals("jdbc:mysql://localhost:3307/bankdirect?serverTimezone=UTC",
                DatabaseBootstrap.replaceHostPort(url, "localhost:3307"));
        assertEquals("jdbc:mysql://192.168.1.10:3306/bankdirect?serverTimezone=UTC",
                DatabaseBootstrap.replaceHostPort(url, "192.168.1.10"));
    }

    @Test
    void bootstrapCreatesSchemaSeedsDataAndProvisionsDefaultUsersIdempotently() throws Exception {
        try (Connection c = open()) {
            DatabaseBootstrap.bootstrapSchemaAndUsers(c);
            DatabaseBootstrap.verifyTables(c);
        }

        AuthService auth = new AuthService(this::open, new PasswordHasher(), Clock.systemUTC(), null);
        AuthIdentity.LoginResponse demoLogin = auth.login(
                DatabaseBootstrap.DEFAULT_DEMO_USER, DatabaseBootstrap.DEFAULT_DEMO_PASSWORD);
        assertFalse(demoLogin.identity().mustChangePassword());
        assertNotNull(demoLogin.identity().customer());

        AuthIdentity.LoginResponse karimLogin = auth.login(
                DatabaseBootstrap.DEFAULT_KARIM_USER, DatabaseBootstrap.DEFAULT_KARIM_PASSWORD);
        assertTrue(karimLogin.identity().mustChangePassword());

        // Change demo password and ensure re-running bootstrap preserves it
        String customPass = "CustomDemoPass2026!";
        auth.changePassword(demoLogin.token(), DatabaseBootstrap.DEFAULT_DEMO_PASSWORD, customPass);

        try (Connection c = open()) {
            DatabaseBootstrap.bootstrapSchemaAndUsers(c);
        }

        AuthIdentity.LoginResponse afterReBootstrap = auth.login(DatabaseBootstrap.DEFAULT_DEMO_USER, customPass);
        assertEquals("demo", afterReBootstrap.identity().user().username());
    }
}
