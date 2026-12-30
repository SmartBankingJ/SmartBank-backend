package ma.bankdirect.fraud;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.UUID;
import ma.bankdirect.exception.BusinessException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OnnxFraudCheckTest {
    private static FraudDetector detector;
    private String url;

    @BeforeAll
    static void initDetector() {
        detector = new FraudDetector();
    }

    @AfterAll
    static void closeDetector() throws Exception {
        detector.close();
    }

    @BeforeEach
    void setUp() throws Exception {
        url = "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE customers(id BIGINT PRIMARY KEY,gender VARCHAR(1),birth_date DATE,"
                    + "city_pop INT,latitude DOUBLE,longitude DOUBLE,merchant_category VARCHAR(40))");
            s.execute("CREATE TABLE accounts(id BIGINT PRIMARY KEY,customer_id BIGINT NOT NULL)");
            s.execute("CREATE TABLE transactions(id BIGINT AUTO_INCREMENT PRIMARY KEY,account_id BIGINT NOT NULL,"
                    + "direction VARCHAR(10) NOT NULL,amount DECIMAL(15,2) NOT NULL,created_at DATETIME NOT NULL)");

            s.execute("INSERT INTO customers VALUES "
                    + "(1,'M','1998-05-12',900000,31.63,-8.00,'grocery_pos'),"
                    + "(2,'F','1990-01-01',500000,31.64,-8.01,'grocery_pos'),"
                    + "(3,'F','1985-03-20',2000000,48.85,2.35,'shopping_net'),"
                    + "(4,NULL,NULL,NULL,NULL,NULL,NULL)");
            s.execute("INSERT INTO accounts VALUES (10,1),(20,2),(30,3),(40,4)");
            s.execute("INSERT INTO transactions(account_id,direction,amount,created_at) VALUES "
                    + "(10,'DEBIT',25.00,'2026-12-07 18:00:00'),"
                    + "(10,'DEBIT',35.00,'2026-12-07 19:00:00')");
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("SHUTDOWN");
        }
    }

    private Connection open() throws Exception {
        return DriverManager.getConnection(url, "sa", "");
    }

    @Test
    void normalTransferPassesAndSuspectTransferIsFlagged() throws Exception {
        OnnxFraudCheck check = new OnnxFraudCheck(detector);
        try (Connection c = open()) {
            FraudCheck.Verdict normal = check.check(
                    c, 1L, 10L, 20L, new BigDecimal("25.00"), LocalDateTime.of(2026, 12, 8, 14, 30));
            assertFalse(normal.fraud());

            FraudCheck.Verdict suspect = check.check(
                    c, 1L, 10L, 30L, new BigDecimal("1500.00"), LocalDateTime.of(2026, 12, 8, 3, 10));
            assertTrue(suspect.fraud());
            assertTrue(suspect.probability() >= 0.06);
        }
    }

    @Test
    void missingCustomerAttributesAreRejected() throws Exception {
        OnnxFraudCheck check = new OnnxFraudCheck(detector);
        try (Connection c = open()) {
            assertThrows(BusinessException.class, () -> check.check(
                    c, 4L, 40L, 20L, new BigDecimal("25.00"), LocalDateTime.of(2026, 12, 8, 14, 30)));
        }
    }
}
