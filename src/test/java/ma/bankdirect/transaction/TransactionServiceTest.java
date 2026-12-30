package ma.bankdirect.transaction;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.sql.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import ma.bankdirect.exception.BusinessException;
import ma.bankdirect.exception.DataAccessException;
import ma.bankdirect.exception.InsufficientFundsException;
import ma.bankdirect.fraud.FraudCheck;
import ma.bankdirect.fraud.FraudDetectedException;
import ma.bankdirect.model.Transaction;
import ma.bankdirect.model.TransferReceipt;
import ma.bankdirect.model.TransferRequest;
import ma.bankdirect.model.enums.Direction;
import ma.bankdirect.model.enums.TransactionStatus;
import ma.bankdirect.model.enums.TransactionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TransactionServiceTest {
    private String url;
    private TransactionService service;

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url, "sa", "");
    }

    @BeforeEach
    void setUp() throws SQLException {
        url = "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE accounts(id BIGINT PRIMARY KEY,customer_id BIGINT NOT NULL,"
                    + "rib VARCHAR(30) NOT NULL,currency CHAR(3) NOT NULL,balance DECIMAL(15,2) NOT NULL,"
                    + "status VARCHAR(20) NOT NULL)");
            s.execute("CREATE TABLE transactions(id BIGINT AUTO_INCREMENT PRIMARY KEY,account_id BIGINT NOT NULL,"
                    + "type VARCHAR(30) NOT NULL,direction VARCHAR(10) NOT NULL,amount DECIMAL(15,2) NOT NULL,"
                    + "balance_after DECIMAL(15,2) NOT NULL,label VARCHAR(255),reference VARCHAR(40) NOT NULL,"
                    + "counterpart_rib VARCHAR(30),status VARCHAR(20) NOT NULL,created_at DATETIME NOT NULL)");
            s.execute("CREATE TABLE fraud_alerts(id BIGINT AUTO_INCREMENT PRIMARY KEY,customer_id BIGINT NOT NULL,"
                    + "from_account_id BIGINT NOT NULL,to_account_id BIGINT NOT NULL,amount DECIMAL(15,2) NOT NULL,"
                    + "probability DOUBLE NOT NULL,reason VARCHAR(255) NOT NULL,created_at DATETIME NOT NULL)");
            s.execute("INSERT INTO accounts VALUES "
                    + "(1,10,'RIB-SOURCE','MAD',100.00,'ACTIVE'),"
                    + "(2,10,'RIB-DEST','MAD',20.00,'ACTIVE'),"
                    + "(3,11,'RIB-OTHER','MAD',500.00,'ACTIVE')");
        }
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T10:15:30Z"), ZoneOffset.UTC);
        service = new TransactionService(this::open, clock);
    }

    @AfterEach
    void closeDatabase() throws SQLException {
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("SHUTDOWN");
        }
    }

    @Test
    void successfulTransferUpdatesBothBalancesAndWritesMatchingLedgerRows() throws Exception {
        TransferReceipt receipt = service.transfer(10,
                new TransferRequest(1, 2L, null, new BigDecimal("25.50"), "Savings"));

        assertEquals(new BigDecimal("74.50"), balance(1));
        assertEquals(new BigDecimal("45.50"), balance(2));
        List<Transaction> ledger = service.listTransactions(10);
        assertEquals(2, ledger.size());
        Transaction debit = ledger.stream().filter(t -> t.getDirection() == Direction.DEBIT).findFirst().orElseThrow();
        Transaction credit = ledger.stream().filter(t -> t.getDirection() == Direction.CREDIT).findFirst().orElseThrow();
        assertEquals(receipt.reference(), debit.getReference());
        assertEquals(receipt.reference(), credit.getReference());
        assertEquals(new BigDecimal("74.50"), debit.getBalanceAfter());
        assertEquals(new BigDecimal("45.50"), credit.getBalanceAfter());
        assertEquals("RIB-DEST", debit.getCounterpartRib());
        assertEquals("RIB-SOURCE", credit.getCounterpartRib());
        assertEquals(TransactionStatus.COMPLETED, debit.getStatus());
        assertEquals(TransactionStatus.COMPLETED, credit.getStatus());
    }

    @Test
    void accountOwnedByAnotherCustomerIsRejectedWithoutChanges() throws Exception {
        assertThrows(BusinessException.class, () -> service.transfer(10,
                new TransferRequest(3, 1L, null, new BigDecimal("10.00"), null)));

        assertEquals(new BigDecimal("100.00"), balance(1));
        assertEquals(new BigDecimal("500.00"), balance(3));
        assertEquals(0, transactionCount());
    }

    @Test
    void externalTransferUsesFraudCheckAndRollsBackWithAlertWhenBlocked() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T10:15:30Z"), ZoneOffset.UTC);
        FraudCheck rule = (c, customerId, from, to, amount, when) ->
                amount.compareTo(new BigDecimal("50.00")) > 0
                        ? new FraudCheck.Verdict(true, 0.92)
                        : new FraudCheck.Verdict(false, 0.01);
        TransactionService guarded = new TransactionService(this::open, clock, rule);

        // Internal transfer is never blocked even above 50.00
        guarded.transfer(10, new TransferRequest(1, 2L, null, new BigDecimal("60.00"), "Internal"));
        assertEquals(new BigDecimal("40.00"), balance(1));
        assertEquals(new BigDecimal("80.00"), balance(2));

        // External transfer below threshold succeeds as BENEFICIARY_TRANSFER
        guarded.transfer(10, new TransferRequest(2, 3L, null, new BigDecimal("10.00"), "External OK"));
        assertEquals(new BigDecimal("70.00"), balance(2));
        assertEquals(new BigDecimal("510.00"), balance(3));
        assertEquals(TransactionType.BENEFICIARY_TRANSFER, service.listTransactions(11).get(0).getType());

        // External transfer above threshold is blocked, rolled back, and logged in fraud_alerts
        assertThrows(FraudDetectedException.class, () -> guarded.transfer(10,
                new TransferRequest(2, 3L, null, new BigDecimal("60.00"), "Suspect")));
        assertEquals(new BigDecimal("70.00"), balance(2));
        assertEquals(new BigDecimal("510.00"), balance(3));
        assertEquals(1, fraudAlertCount());
    }

    @Test
    void insufficientFundsIsRejectedWithoutChanges() throws Exception {
        assertThrows(InsufficientFundsException.class, () -> service.transfer(10,
                new TransferRequest(1, 2L, null, new BigDecimal("100.01"), null)));

        assertEquals(new BigDecimal("100.00"), balance(1));
        assertEquals(new BigDecimal("20.00"), balance(2));
        assertEquals(0, transactionCount());
    }

    @Test
    void ledgerInsertFailureRollsBackBalanceUpdatesAndDebitRow() throws Exception {
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("ALTER TABLE transactions ADD CONSTRAINT no_credit CHECK (direction <> 'CREDIT')");
        }

        assertThrows(DataAccessException.class, () -> service.transfer(10,
                new TransferRequest(1, 2L, null, new BigDecimal("10.00"), null)));

        assertEquals(new BigDecimal("100.00"), balance(1));
        assertEquals(new BigDecimal("20.00"), balance(2));
        assertEquals(0, transactionCount());
    }

    @Test
    void listingIsCustomerScopedAndNewestFirst() throws Exception {
        service.transfer(10, new TransferRequest(1, 2L, null, new BigDecimal("1.00"), null));
        service.transfer(10, new TransferRequest(2, 1L, null, new BigDecimal("2.00"), null));

        List<Transaction> customerTransactions = service.listTransactions(10);
        assertEquals(4, customerTransactions.size());
        assertEquals(0, service.listTransactions(11).size());
        assertTrue(customerTransactions.get(0).getId() > customerTransactions.get(1).getId());
        assertTrue(customerTransactions.get(1).getId() > customerTransactions.get(2).getId());
        assertTrue(customerTransactions.get(2).getId() > customerTransactions.get(3).getId());
    }

    @Test
    void amountWithMoreThanTwoDecimalPlacesIsRejected() {
        assertThrows(BusinessException.class, () -> service.transfer(10,
                new TransferRequest(1, 2L, null, new BigDecimal("1.001"), null)));
    }

    private BigDecimal balance(long accountId) throws SQLException {
        try (Connection c = open();
             PreparedStatement s = c.prepareStatement("SELECT balance FROM accounts WHERE id=?")) {
            s.setLong(1, accountId);
            try (ResultSet r = s.executeQuery()) {
                assertTrue(r.next());
                return r.getBigDecimal(1);
            }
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

    private int fraudAlertCount() throws SQLException {
        try (Connection c = open();
             Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT COUNT(*) FROM fraud_alerts")) {
            assertTrue(r.next());
            return r.getInt(1);
        }
    }
}
