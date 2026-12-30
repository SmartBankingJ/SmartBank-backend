package ma.bankdirect.api;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.*;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import ma.bankdirect.auth.AuthService;
import ma.bankdirect.chat.ChatbotService;
import ma.bankdirect.db.AuthSchema;
import ma.bankdirect.fraud.FraudCheck;
import ma.bankdirect.security.PasswordHasher;
import ma.bankdirect.transaction.TransactionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TransactionApiTest {
    private static final String PASSWORD = "Transaction-test-password-2026!";
    private static final String PASSWORD_HASH = new PasswordHasher().hash(PASSWORD);

    private String url;
    private AuthService auth;
    private AuthServer server;
    private HttpClient client;
    private String customerOneToken;
    private String customerTwoToken;
    private String staffToken;

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url, "sa", "");
    }

    @BeforeEach
    void setUp() throws Exception {
        url = "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE customers(id BIGINT PRIMARY KEY,first_name VARCHAR(80),last_name VARCHAR(80),"
                    + "cin VARCHAR(20) UNIQUE,email VARCHAR(120),phone VARCHAR(30),address VARCHAR(255),advisor_id BIGINT)");
            s.execute("INSERT INTO customers(id,first_name,last_name,cin,email) VALUES "
                    + "(1,'One','Customer','CIN001','one@example.test'),"
                    + "(2,'Two','Customer','CIN002','two@example.test')");
            s.execute("CREATE TABLE users(id BIGINT AUTO_INCREMENT PRIMARY KEY,username VARCHAR(60) UNIQUE NOT NULL,"
                    + "password_hash VARCHAR(255) NOT NULL,role VARCHAR(20) NOT NULL,status VARCHAR(20) NOT NULL,"
                    + "failed_attempts INT NOT NULL DEFAULT 0,customer_id BIGINT NULL)");
            AuthSchema.migrate(c);
            s.execute("CREATE TABLE accounts(id BIGINT PRIMARY KEY,customer_id BIGINT NOT NULL,rib VARCHAR(30) NOT NULL,"
                    + "type VARCHAR(20) NOT NULL,currency CHAR(3) NOT NULL,balance DECIMAL(15,2) NOT NULL,"
                    + "status VARCHAR(20) NOT NULL,opened_at DATETIME NOT NULL)");
            s.execute("CREATE TABLE transactions(id BIGINT AUTO_INCREMENT PRIMARY KEY,account_id BIGINT NOT NULL,"
                    + "type VARCHAR(30) NOT NULL,direction VARCHAR(10) NOT NULL,amount DECIMAL(15,2) NOT NULL CHECK(amount>0),"
                    + "balance_after DECIMAL(15,2) NOT NULL,label VARCHAR(255),reference VARCHAR(40) NOT NULL,"
                    + "counterpart_rib VARCHAR(30),status VARCHAR(20) NOT NULL,created_at DATETIME NOT NULL,"
                    + "FOREIGN KEY(account_id) REFERENCES accounts(id))");
            s.execute("CREATE TABLE IF NOT EXISTS fraud_alerts(id BIGINT AUTO_INCREMENT PRIMARY KEY,customer_id BIGINT NOT NULL,"
                    + "from_account_id BIGINT NOT NULL,to_account_id BIGINT NOT NULL,amount DECIMAL(15,2) NOT NULL,"
                    + "probability DOUBLE NOT NULL,reason VARCHAR(255) NOT NULL,created_at DATETIME NOT NULL)");
            LocalDateTime openedAt = LocalDateTime.of(2026, 1, 1, 0, 0);
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO accounts(id,customer_id,rib,type,currency,balance,status,opened_at) VALUES (?,?,?,?,?,?,?,?)")) {
                insertAccount(p, 1, 1, "123456789012345678901234", "100.00", openedAt);
                insertAccount(p, 2, 1, "234567890123456789012345", "10.00", openedAt);
                insertAccount(p, 3, 2, "345678901234567890123456", "100.00", openedAt);
            }
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO users(username,password_hash,role,status,customer_id) VALUES (?,?,?,'ACTIVE',?)")) {
                insertUser(p, "customer-one", "CUSTOMER", 1L);
                insertUser(p, "customer-two", "CUSTOMER", 2L);
                insertUser(p, "staff", "ADVISOR", null);
            }
        }

        Clock clock = Clock.fixed(LocalDateTime.of(2026, 12, 1, 10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        PasswordHasher passwords = new PasswordHasher();
        auth = new AuthService(this::open, passwords, clock, null);
        customerOneToken = auth.login("customer-one", PASSWORD).token();
        customerTwoToken = auth.login("customer-two", PASSWORD).token();
        staffToken = auth.login("staff", PASSWORD).token();
        server = new AuthServer(auth, new ChatbotService(), new TransactionService(this::open, clock), 0);
        server.start();
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void close() throws Exception {
        if (server != null) server.close();
        if (url != null) {
            try (Connection c = open(); Statement s = c.createStatement()) {
                s.execute("SHUTDOWN");
            }
        }
    }

    @Test
    void successfulTransferReturnsCreatedReceiptAndMaskedTransactionDto() throws Exception {
        HttpResponse<String> transferred = post("/transactions/transfers", customerOneToken,
                "{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":25.50,\"label\":\"Savings\"}");

        assertEquals(201, transferred.statusCode());
        JsonObject receipt = json(transferred);
        assertTrue(receipt.has("reference"));
        assertEquals(new BigDecimal("25.50"), receipt.get("amount").getAsBigDecimal());
        assertEquals(new BigDecimal("74.50"), receipt.get("newBalance").getAsBigDecimal());
        assertTrue(receipt.get("executedAt").getAsString().startsWith("2026-12-01T10:00"));
        assertEquals(new BigDecimal("74.50"), balance(1));
        assertEquals(new BigDecimal("35.50"), balance(2));

        JsonObject listing = json(get("/transactions", customerOneToken));
        assertEquals(2, listing.get("totalCount").getAsLong());
        JsonObject debit = listing.getAsJsonArray("transactions").get(1).getAsJsonObject();
        assertEquals("DEBIT", debit.get("direction").getAsString());
        assertEquals("2345 ... 2345", debit.get("counterpartRib").getAsString());
        assertFalse(debit.get("counterpartRib").getAsString().contains("234567890123456789012345"));
        assertEquals("COMPLETED", debit.get("status").getAsString());
    }

    @Test
    void missingInvalidAndNonCustomerAuthenticationAreRejected() throws Exception {
        assertEquals(401, get("/transactions", null).statusCode());
        assertEquals(401, get("/transactions", "not-a-valid-token").statusCode());
        assertEquals(403, get("/transactions", staffToken).statusCode());
    }

    @Test
    void transactionsAndTransfersAreScopedToAuthenticatedCustomer() throws Exception {
        assertEquals(201, post("/transactions/transfers", customerOneToken,
                "{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":1.00}").statusCode());

        JsonObject otherCustomersListing = json(get("/transactions", customerTwoToken));
        assertEquals(0, otherCustomersListing.get("totalCount").getAsLong());

        HttpResponse<String> crossCustomerTransfer = post("/transactions/transfers", customerTwoToken,
                "{\"fromAccountId\":1,\"toAccountId\":3,\"amount\":1.00}");
        assertEquals(400, crossCustomerTransfer.statusCode());
        assertFalse(crossCustomerTransfer.body().contains("ownership"));
        assertEquals(new BigDecimal("99.00"), balance(1));
        assertEquals(new BigDecimal("100.00"), balance(3));

        HttpResponse<String> suppliedCustomerId = post("/transactions/transfers", customerTwoToken,
                "{\"customerId\":1,\"fromAccountId\":3,\"toAccountId\":3,\"amount\":1.00}");
        assertEquals(400, suppliedCustomerId.statusCode());
    }

    @Test
    void malformedTransferFieldsUseTheStandardInvalidInputResponse() throws Exception {
        for (String body : new String[] {
                "{\"fromAccountId\":1.5,\"toAccountId\":2,\"amount\":1}",
                "{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":\"1.00\"}",
                "{\"fromAccountId\":1,\"amount\":1}"
        }) {
            HttpResponse<String> response = post("/transactions/transfers", customerOneToken, body);
            assertEquals(400, response.statusCode());
            assertEquals("INVALID_INPUT", json(response).get("code").getAsString());
        }
    }

    @Test
    void insufficientFundsReturnsConflictWithoutWritingLedgerOrChangingBalances() throws Exception {
        HttpResponse<String> response = post("/transactions/transfers", customerOneToken,
                "{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":100.01}");

        assertEquals(409, response.statusCode());
        assertEquals("INSUFFICIENT_FUNDS", json(response).get("code").getAsString());
        assertEquals(new BigDecimal("100.00"), balance(1));
        assertEquals(new BigDecimal("10.00"), balance(2));
        assertEquals(0, transactionCount());
    }

    @Test
    void transactionDatabaseFailuresReturnGenericServiceUnavailable() throws Exception {
        server.close();
        server = new AuthServer(auth, new ChatbotService(),
                new TransactionService(() -> { throw new SQLException("sensitive database detail"); }), 0);
        server.start();

        HttpResponse<String> response = get("/transactions", customerOneToken);
        assertEquals(503, response.statusCode());
        assertEquals("SERVICE_UNAVAILABLE", json(response).get("code").getAsString());
        assertFalse(response.body().contains("sensitive database detail"));
    }

    @Test
    void paginationDefaultsAndMaximumPageSizeAreAppliedWithStableOrdering() throws Exception {
        seedTransactions(105);

        JsonObject defaults = json(get("/transactions", customerOneToken));
        assertEquals(1, defaults.get("page").getAsInt());
        assertEquals(50, defaults.get("pageSize").getAsInt());
        assertEquals(105, defaults.get("totalCount").getAsInt());
        JsonArray firstPage = defaults.getAsJsonArray("transactions");
        assertEquals(50, firstPage.size());
        assertTrue(firstPage.get(0).getAsJsonObject().get("id").getAsLong()
                > firstPage.get(1).getAsJsonObject().get("id").getAsLong());

        JsonObject maxPage = json(get("/transactions?page=1&pageSize=100", customerOneToken));
        assertEquals(100, maxPage.get("pageSize").getAsInt());
        assertEquals(100, maxPage.getAsJsonArray("transactions").size());
        JsonObject lastPage = json(get("/transactions?page=2&pageSize=100", customerOneToken));
        assertEquals(5, lastPage.getAsJsonArray("transactions").size());

        assertEquals(400, get("/transactions?page=1&pageSize=101", customerOneToken).statusCode());
        assertEquals(400, get("/transactions?page=9223372036854775807&pageSize=100", customerOneToken).statusCode());
    }

    private void insertAccount(PreparedStatement p, long id, long customerId, String rib, String balance,
            LocalDateTime openedAt) throws SQLException {
        p.setLong(1, id);
        p.setLong(2, customerId);
        p.setString(3, rib);
        p.setString(4, "CURRENT");
        p.setString(5, "MAD");
        p.setBigDecimal(6, new BigDecimal(balance));
        p.setString(7, "ACTIVE");
        p.setTimestamp(8, Timestamp.valueOf(openedAt));
        p.executeUpdate();
    }

    private void insertUser(PreparedStatement p, String username, String role, Long customerId) throws SQLException {
        p.setString(1, username);
        p.setString(2, PASSWORD_HASH);
        p.setString(3, role);
        if (customerId == null) p.setNull(4, Types.BIGINT); else p.setLong(4, customerId);
        p.executeUpdate();
    }

    private void seedTransactions(int count) throws SQLException {
        String sql = "INSERT INTO transactions(account_id,type,direction,amount,balance_after,label,reference,"
                + "counterpart_rib,status,created_at) VALUES (1,'DEPOSIT','CREDIT',1.00,100.00,NULL,?,NULL,'COMPLETED',?)";
        try (Connection c = open(); PreparedStatement p = c.prepareStatement(sql)) {
            LocalDateTime base = LocalDateTime.of(2026, 1, 1, 0, 0);
            for (int i = 0; i < count; i++) {
                p.setString(1, "seed-" + i);
                p.setTimestamp(2, Timestamp.valueOf(base.plusSeconds(i)));
                p.executeUpdate();
            }
        }
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.port() + path);
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private BigDecimal balance(long accountId) throws SQLException {
        try (Connection c = open();
             PreparedStatement p = c.prepareStatement("SELECT balance FROM accounts WHERE id=?")) {
            p.setLong(1, accountId);
            try (ResultSet r = p.executeQuery()) {
                assertTrue(r.next());
                return r.getBigDecimal(1);
            }
        }
    }

    @Test
    void externalTransferByRibReturns409FraudSuspectedAndRecordsAlertWhenBlocked() throws Exception {
        server.close();
        Clock clock = Clock.fixed(LocalDateTime.of(2026, 12, 1, 10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        FraudCheck rule = (c, customerId, from, to, amount, when) ->
                amount.compareTo(new BigDecimal("50.00")) > 0
                        ? new FraudCheck.Verdict(true, 0.91)
                        : new FraudCheck.Verdict(false, 0.02);
        server = new AuthServer(auth, new ChatbotService(),
                new TransactionService(this::open, clock, rule), 0);
        server.start();

        HttpResponse<String> allowed = post("/transactions/transfers", customerOneToken,
                "{\"fromAccountId\":1,\"toRib\":\"345678901234567890123456\",\"amount\":20.00,\"label\":\"Loyer\"}");
        assertEquals(201, allowed.statusCode());
        assertEquals(new BigDecimal("80.00"), balance(1));
        assertEquals(new BigDecimal("120.00"), balance(3));

        HttpResponse<String> blocked = post("/transactions/transfers", customerOneToken,
                "{\"fromAccountId\":1,\"toRib\":\"345678901234567890123456\",\"amount\":60.00,\"label\":\"Suspect\"}");
        assertEquals(409, blocked.statusCode());
        JsonObject body = json(blocked);
        assertEquals("FRAUD_SUSPECTED", body.get("code").getAsString());
        assertEquals(0.91, body.get("probability").getAsDouble(), 1e-6);
        assertEquals(new BigDecimal("80.00"), balance(1));
        assertEquals(new BigDecimal("120.00"), balance(3));
        assertEquals(1, fraudAlertCount());
    }

    private int fraudAlertCount() throws SQLException {
        try (Connection c = open();
             Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT COUNT(*) FROM fraud_alerts")) {
            assertTrue(r.next());
            return r.getInt(1);
        }
    }

    private int transactionCount() throws SQLException {
        try (Connection c = open();
             Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT COUNT(*) FROM transactions")) {
            assertTrue(r.next());
            return r.getInt(1);
        }
    }
}
