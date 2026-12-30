package ma.bankdirect.fraud;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;

/** Contract between transaction execution and fraud evaluation. */
@FunctionalInterface
public interface FraudCheck {
    record Verdict(boolean fraud, double probability) {}

    Verdict check(Connection connection, long customerId, long fromAccountId,
                  long toAccountId, BigDecimal amount, LocalDateTime when) throws SQLException;

    /** No-op check used when fraud detection is disabled (e.g. unit tests without ML). */
    static FraudCheck none() {
        return (connection, customerId, fromAccountId, toAccountId, amount, when) -> new Verdict(false, 0.0);
    }
}
