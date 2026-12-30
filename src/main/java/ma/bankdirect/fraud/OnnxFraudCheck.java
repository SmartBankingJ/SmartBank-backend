package ma.bankdirect.fraud;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;
import ma.bankdirect.exception.BusinessException;

/**
 * Adapts {@link FraudDetector} to {@link FraudCheck} by reading payer, payee,
 * and debit history directly from the active SQL connection.
 */
public final class OnnxFraudCheck implements FraudCheck {
    private static final String PAYER_SQL =
            "SELECT gender, birth_date, city_pop, latitude, longitude FROM customers WHERE id = ?";
    private static final String PAYEE_SQL =
            "SELECT c.latitude, c.longitude, c.merchant_category "
            + "FROM accounts a JOIN customers c ON c.id = a.customer_id WHERE a.id = ?";
    private static final String HISTORY_SQL =
            "SELECT COUNT(*), COALESCE(AVG(amount), 0), MAX(created_at) "
            + "FROM transactions WHERE account_id = ? AND direction = 'DEBIT'";

    private final FraudDetector detector;

    public OnnxFraudCheck(FraudDetector detector) {
        this.detector = Objects.requireNonNull(detector, "detector");
    }

    @Override
    public Verdict check(Connection connection, long customerId, long fromAccountId,
                         long toAccountId, BigDecimal amount, LocalDateTime when) throws SQLException {
        PayerInfo payer = loadPayer(connection, customerId);
        PayeeInfo payee = loadPayee(connection, toAccountId);
        DebitHistory history = loadDebitHistory(connection, fromAccountId);

        try {
            FraudInputer input = new FeatureBuilder()
                    .amt(amount.doubleValue())
                    .category(payee.merchantCategory())
                    .transactionTime(when)
                    .lastTxTime(history.lastTxTime())
                    .gender(payer.gender())
                    .birthDate(payer.birthDate())
                    .cityPop(payer.cityPop())
                    .userLat(payer.latitude())
                    .userLon(payer.longitude())
                    .merchLat(payee.latitude())
                    .merchLon(payee.longitude())
                    .nPrevTx(history.count())
                    .avgPrevAmt(history.avgAmount())
                    .build();

            FraudResult result = detector.predict(input);
            return new Verdict(result.getResult(), result.getScore());
        } catch (IllegalArgumentException e) {
            throw new BusinessException("Données client invalides pour l'analyse anti-fraude.");
        }
    }

    private PayerInfo loadPayer(Connection c, long customerId) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(PAYER_SQL)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    throw incompleteData();
                }
                String gender = r.getString("gender");
                Date birthDate = r.getDate("birth_date");
                Integer cityPop = r.getObject("city_pop", Integer.class);
                Double lat = r.getObject("latitude", Double.class);
                Double lon = r.getObject("longitude", Double.class);
                if (gender == null || birthDate == null || cityPop == null || lat == null || lon == null) {
                    throw incompleteData();
                }
                return new PayerInfo(gender, birthDate.toLocalDate(), cityPop, lat, lon);
            }
        }
    }

    private PayeeInfo loadPayee(Connection c, long toAccountId) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(PAYEE_SQL)) {
            s.setLong(1, toAccountId);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    throw incompleteData();
                }
                Double lat = r.getObject("latitude", Double.class);
                Double lon = r.getObject("longitude", Double.class);
                String category = r.getString("merchant_category");
                if (lat == null || lon == null || category == null || category.isBlank()) {
                    throw incompleteData();
                }
                return new PayeeInfo(lat, lon, category);
            }
        }
    }

    private DebitHistory loadDebitHistory(Connection c, long fromAccountId) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(HISTORY_SQL)) {
            s.setLong(1, fromAccountId);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    return new DebitHistory(0, 0.0, null);
                }
                int count = r.getInt(1);
                double avgAmount = r.getDouble(2);
                Timestamp lastTs = r.getTimestamp(3);
                return new DebitHistory(count, avgAmount, lastTs == null ? null : lastTs.toLocalDateTime());
            }
        }
    }

    private static BusinessException incompleteData() {
        return new BusinessException("Données client incomplètes pour l'analyse anti-fraude.");
    }

    private record PayerInfo(String gender, LocalDate birthDate, int cityPop, double latitude, double longitude) {}

    private record PayeeInfo(double latitude, double longitude, String merchantCategory) {}

    private record DebitHistory(int count, double avgAmount, LocalDateTime lastTxTime) {}
}
