package ma.bankdirect.products;

import java.sql.*;
import java.time.LocalDate;
import java.util.*;

/** JDBC persistence for the customer Menu. All queries are scoped to the authenticated customer id. */
public final class ProductsRepository {
    @FunctionalInterface public interface Connections { Connection open() throws SQLException; }

    public static final Map<String, Integer> LIMIT_MAXIMA;
    public static final List<String> OPTION_KEYS = List.of(
            "paiement.sansContact", "paiement.tpeMaroc", "paiement.enLigneMaroc",
            "paiement.tpeEtranger", "paiement.enLigneEtranger",
            "retrait.gabEtranger", "retrait.gabMarocConfreres");
    private static final Map<String, Integer> DEFAULT_LIMITS;
    static {
        Map<String, Integer> maxima = new LinkedHashMap<>();
        maxima.put("national.cash", 4000);
        maxima.put("national.tpe", 7000);
        maxima.put("national.ecom", 7000);
        maxima.put("international.cash", 4000);
        maxima.put("international.tpe", 7000);
        maxima.put("international.ecom", 7000);
        LIMIT_MAXIMA = Collections.unmodifiableMap(maxima);
        DEFAULT_LIMITS = LIMIT_MAXIMA;
    }

    private final Connections connections;
    public ProductsRepository(Connections connections) { this.connections = Objects.requireNonNull(connections); }

    public List<Map<String, Object>> cards(long customerId) throws SQLException {
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement accounts = c.prepareStatement(
                        "SELECT id FROM accounts WHERE customer_id=? AND type='CURRENT' AND status='ACTIVE' ORDER BY id")) {
                    accounts.setLong(1, customerId);
                    try (ResultSet r = accounts.executeQuery()) {
                        while (r.next()) ensureDemoCard(c, customerId, r.getLong(1));
                    }
                }
                c.commit();
            } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        }
        try (Connection c = connections.open()) { return readCards(c, customerId); }
    }

    private void ensureDemoCard(Connection c, long customerId, long accountId) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO product_cards(customer_id,account_id,masked_number,blocked) VALUES(?,?,?,TRUE) "
                        + "ON DUPLICATE KEY UPDATE id=LAST_INSERT_ID(id)")) {
            insert.setLong(1, customerId); insert.setLong(2, accountId);
            insert.setString(3, "477910******" + String.format(Locale.ROOT, "%04d", accountId % 10000));
            insert.executeUpdate();
        }
        long cardId;
        try (PreparedStatement query = c.prepareStatement(
                "SELECT id FROM product_cards WHERE customer_id=? AND account_id=?")) {
            query.setLong(1, customerId); query.setLong(2, accountId);
            try (ResultSet r = query.executeQuery()) { if (!r.next()) return; cardId = r.getLong(1); }
        }
        try (PreparedStatement option = c.prepareStatement(
                "INSERT INTO product_card_options(card_id,option_key,enabled) VALUES(?,?,FALSE) "
                        + "ON DUPLICATE KEY UPDATE option_key=VALUES(option_key)")) {
            for (String key : OPTION_KEYS) { option.setLong(1, cardId); option.setString(2, key); option.addBatch(); }
            option.executeBatch();
        }
        try (PreparedStatement limit = c.prepareStatement(
                "INSERT INTO product_card_limits(card_id,limit_key,amount) VALUES(?,?,?) "
                        + "ON DUPLICATE KEY UPDATE limit_key=VALUES(limit_key)")) {
            for (Map.Entry<String, Integer> item : DEFAULT_LIMITS.entrySet()) {
                limit.setLong(1, cardId); limit.setString(2, item.getKey()); limit.setInt(3, item.getValue()); limit.addBatch();
            }
            limit.executeBatch();
        }
    }

    private List<Map<String, Object>> readCards(Connection c, long customerId) throws SQLException {
        String sql = "SELECT pc.id,pc.account_id,pc.masked_number,pc.blocked,a.type "
                + "FROM product_cards pc JOIN accounts a ON a.id=pc.account_id "
                + "WHERE pc.customer_id=? ORDER BY pc.id";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    long cardId = r.getLong("id");
                    boolean blocked = r.getBoolean("blocked");
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", cardId); row.put("accountId", r.getLong("account_id"));
                    row.put("maskedNumber", r.getString("masked_number"));
                    row.put("accountType", r.getString("type")); row.put("status", blocked ? "BLOCKED_DEMO" : "ACTIVE");
                    row.put("blocked", blocked);
                    Map<String, Boolean> options = readOptions(c, cardId);
                    if (blocked) options.replaceAll((key, enabled) -> false);
                    row.put("options", options); row.put("limits", readLimits(c, cardId));
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    private Map<String, Boolean> readOptions(Connection c, long cardId) throws SQLException {
        Map<String, Boolean> options = new LinkedHashMap<>();
        for (String key : OPTION_KEYS) options.put(key, false);
        try (PreparedStatement s = c.prepareStatement("SELECT option_key,enabled FROM product_card_options WHERE card_id=?")) {
            s.setLong(1, cardId);
            try (ResultSet r = s.executeQuery()) { while (r.next()) options.put(r.getString(1), r.getBoolean(2)); }
        }
        return options;
    }

    private Map<String, Integer> readLimits(Connection c, long cardId) throws SQLException {
        Map<String, Integer> limits = new LinkedHashMap<>(DEFAULT_LIMITS);
        try (PreparedStatement s = c.prepareStatement("SELECT limit_key,amount FROM product_card_limits WHERE card_id=?")) {
            s.setLong(1, cardId);
            try (ResultSet r = s.executeQuery()) { while (r.next()) limits.put(r.getString(1), r.getInt(2)); }
        }
        return limits;
    }

    public void saveOptions(long customerId, long cardId, Map<String, Boolean> options) throws SQLException {
        boolean blocked = Boolean.TRUE.equals(options.get("carte.bloquee"));
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                requireCard(c, customerId, cardId, true);
                try (PreparedStatement update = c.prepareStatement("UPDATE product_cards SET blocked=? WHERE id=?")) {
                    update.setBoolean(1, blocked); update.setLong(2, cardId); update.executeUpdate();
                }
                try (PreparedStatement upsert = c.prepareStatement(
                        "INSERT INTO product_card_options(card_id,option_key,enabled) VALUES(?,?,?) "
                                + "ON DUPLICATE KEY UPDATE enabled=VALUES(enabled)")) {
                    for (String key : OPTION_KEYS) {
                        upsert.setLong(1, cardId); upsert.setString(2, key);
                        upsert.setBoolean(3, !blocked && Boolean.TRUE.equals(options.get(key))); upsert.addBatch();
                    }
                    upsert.executeBatch();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        }
    }

    public void saveLimits(long customerId, long cardId, Map<String, Integer> limits) throws SQLException {
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                requireCard(c, customerId, cardId, true);
                try (PreparedStatement upsert = c.prepareStatement(
                        "INSERT INTO product_card_limits(card_id,limit_key,amount) VALUES(?,?,?) "
                                + "ON DUPLICATE KEY UPDATE amount=VALUES(amount)")) {
                    for (String key : LIMIT_MAXIMA.keySet()) {
                        upsert.setLong(1, cardId); upsert.setString(2, key); upsert.setInt(3, limits.get(key)); upsert.addBatch();
                    }
                    upsert.executeBatch();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        }
    }

    public Map<String, Object> accountDetails(long customerId, long accountId) throws SQLException {
        String sql = "SELECT a.id,a.type,a.rib,a.currency,a.status,c.first_name,c.last_name,c.address "
                + "FROM accounts a JOIN customers c ON c.id=a.customer_id WHERE a.customer_id=? AND a.id=?";
        try (Connection c = connections.open(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId); s.setLong(2, accountId);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) return null;
                String rib = Objects.toString(r.getString("rib"), "").replaceAll("\\D", "");
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("id", r.getLong("id")); result.put("type", r.getString("type"));
                result.put("label", accountLabel(r.getString("type"))); result.put("rib", rib);
                result.put("iban", iban(rib)); result.put("bic", "BMCEMAMC");
                result.put("currency", r.getString("currency"));
                result.put("holder", (Objects.toString(r.getString("first_name"), "") + " "
                        + Objects.toString(r.getString("last_name"), "")).trim());
                result.put("address", Objects.toString(r.getString("address"), ""));
                result.put("bankCode", part(rib, 0, 3)); result.put("branchCode", part(rib, 3, 6));
                result.put("accountNumber", part(rib, 6, Math.max(6, rib.length() - 2)));
                result.put("ribKey", part(rib, Math.max(0, rib.length() - 2), rib.length()));
                return result;
            }
        }
    }

    public List<Map<String, Object>> checkbooks(long customerId) throws SQLException {
        String sql = "SELECT q.id,q.account_id,q.cheque_type,q.cheque_count,q.status,q.reference,q.created_at,"
                + "a.type,a.rib FROM product_checkbook_requests q JOIN accounts a ON a.id=q.account_id "
                + "WHERE q.customer_id=? ORDER BY q.created_at DESC,q.id DESC";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection c = connections.open(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", r.getLong("id")); row.put("accountId", r.getLong("account_id"));
                    row.put("accountLabel", accountLabel(r.getString("type")) + " •••• " + lastFour(r.getString("rib")));
                    row.put("chequeType", r.getString("cheque_type")); row.put("chequeCount", r.getInt("cheque_count"));
                    row.put("status", r.getString("status")); row.put("reference", r.getString("reference"));
                    row.put("createdAt", r.getTimestamp("created_at").toLocalDateTime().toString()); rows.add(row);
                }
            }
        }
        return rows;
    }

    public Map<String, Object> createCheckbook(long customerId, long accountId, String type, int count) throws SQLException {
        String accountQuery = "SELECT a.type,a.rib FROM accounts a WHERE a.id=? AND a.customer_id=? AND a.status='ACTIVE' FOR UPDATE";
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                String accountType, rib;
                try (PreparedStatement s = c.prepareStatement(accountQuery)) {
                    s.setLong(1, accountId); s.setLong(2, customerId);
                    try (ResultSet r = s.executeQuery()) {
                        if (!r.next() || !"CURRENT".equals(r.getString("type"))) throw new IllegalArgumentException("Compte courant introuvable.");
                        accountType = r.getString("type"); rib = r.getString("rib");
                    }
                }
                String ref = reference("CHQ"); long id;
                try (PreparedStatement s = c.prepareStatement(
                        "INSERT INTO product_checkbook_requests(customer_id,account_id,cheque_type,cheque_count,status,reference) "
                                + "VALUES(?,?,?,?,'RECORDED_DEMO',?)", Statement.RETURN_GENERATED_KEYS)) {
                    s.setLong(1, customerId); s.setLong(2, accountId); s.setString(3, type); s.setInt(4, count); s.setString(5, ref);
                    s.executeUpdate(); try (ResultSet keys = s.getGeneratedKeys()) { keys.next(); id = keys.getLong(1); }
                }
                c.commit();
                Map<String, Object> result = new LinkedHashMap<>(); result.put("id", id); result.put("accountId", accountId);
                result.put("accountLabel", accountLabel(accountType) + " •••• " + lastFour(rib)); result.put("chequeType", type);
                result.put("chequeCount", count); result.put("status", "RECORDED_DEMO"); result.put("reference", ref);
                result.put("createdAt", LocalDate.now().toString()); return result;
            } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        }
    }

    public Map<String, Object> createOpposition(long customerId, long cardId, String incidentType,
            boolean secretLost, LocalDate incidentDate, String incidentTime, String city, String country) throws SQLException {
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                Map<String, Object> card = requireCard(c, customerId, cardId, true);
                try (PreparedStatement s = c.prepareStatement("UPDATE product_cards SET blocked=TRUE WHERE id=?")) {
                    s.setLong(1, cardId); s.executeUpdate();
                }
                try (PreparedStatement s = c.prepareStatement("UPDATE product_card_options SET enabled=FALSE WHERE card_id=?")) {
                    s.setLong(1, cardId); s.executeUpdate();
                }
                String ref = reference("OPP"); long id;
                try (PreparedStatement s = c.prepareStatement(
                        "INSERT INTO product_opposition_requests(customer_id,card_id,incident_type,secret_lost,incident_date,incident_time,city,country,reference,status) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,'RECORDED_DEMO')", Statement.RETURN_GENERATED_KEYS)) {
                    s.setLong(1, customerId); s.setLong(2, cardId); s.setString(3, incidentType); s.setBoolean(4, secretLost);
                    s.setDate(5, java.sql.Date.valueOf(incidentDate)); s.setTime(6, Time.valueOf(incidentTime));
                    s.setString(7, city); s.setString(8, country); s.setString(9, ref); s.executeUpdate();
                    try (ResultSet keys = s.getGeneratedKeys()) { keys.next(); id = keys.getLong(1); }
                }
                c.commit();
                Map<String, Object> result = new LinkedHashMap<>(); result.put("id", id); result.put("reference", ref);
                result.put("cardId", cardId); result.put("maskedNumber", card.get("maskedNumber"));
                result.put("status", "RECORDED_DEMO"); result.put("blockedInDemo", true); return result;
            } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        }
    }

    public List<Map<String, Object>> oppositions(long customerId) throws SQLException {
        String sql = "SELECT q.id,q.card_id,q.incident_type,q.secret_lost,q.incident_date,q.incident_time,q.city,q.country,"
                + "q.reference,q.status,q.created_at,pc.masked_number FROM product_opposition_requests q "
                + "JOIN product_cards pc ON pc.id=q.card_id WHERE q.customer_id=? ORDER BY q.created_at DESC,q.id DESC";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection c = connections.open(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> row = new LinkedHashMap<>(); row.put("id", r.getLong("id"));
                    row.put("cardId", r.getLong("card_id")); row.put("maskedNumber", r.getString("masked_number"));
                    row.put("incidentType", r.getString("incident_type")); row.put("secretLost", r.getBoolean("secret_lost"));
                    row.put("incidentDate", r.getDate("incident_date").toString()); row.put("incidentTime", r.getTime("incident_time").toString());
                    row.put("city", r.getString("city")); row.put("country", r.getString("country"));
                    row.put("reference", r.getString("reference")); row.put("status", r.getString("status"));
                    row.put("createdAt", r.getTimestamp("created_at").toLocalDateTime().toString()); rows.add(row);
                }
            }
        }
        return rows;
    }

    public List<Map<String, Object>> prepaidAccounts(long customerId) throws SQLException {
        String sql = "SELECT id,rib,currency,balance FROM accounts WHERE customer_id=? AND type='PREPAID' AND status='ACTIVE' ORDER BY id";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection c = connections.open(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> row = new LinkedHashMap<>(); row.put("id", r.getLong("id"));
                    row.put("label", "Carte prépayée •••• " + lastFour(r.getString("rib")));
                    row.put("currency", r.getString("currency")); row.put("balance", r.getBigDecimal("balance")); rows.add(row);
                }
            }
        }
        return rows;
    }

    public List<Map<String, Object>> rechargeHistory(long customerId) throws SQLException {
        String sql = "SELECT t.id,t.amount,t.label,t.reference,t.status,t.created_at,a.rib FROM transactions t "
                + "JOIN accounts a ON a.id=t.account_id WHERE a.customer_id=? AND t.type='CARD_TOPUP' "
                + "ORDER BY t.created_at DESC,t.id DESC LIMIT 100";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection c = connections.open(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> row = new LinkedHashMap<>(); row.put("id", r.getLong("id"));
                    row.put("amount", r.getBigDecimal("amount")); row.put("label", r.getString("label"));
                    row.put("reference", r.getString("reference")); row.put("status", r.getString("status"));
                    row.put("account", "•••• " + lastFour(r.getString("rib")));
                    row.put("createdAt", r.getTimestamp("created_at").toLocalDateTime().toString()); rows.add(row);
                }
            }
        }
        return rows;
    }

    private Map<String, Object> requireCard(Connection c, long customerId, long cardId, boolean lock) throws SQLException {
        String sql = "SELECT id,masked_number,account_id FROM product_cards WHERE id=? AND customer_id=?" + (lock ? " FOR UPDATE" : "");
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, cardId); s.setLong(2, customerId);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException("Carte introuvable pour ce client.");
                Map<String, Object> result = new LinkedHashMap<>(); result.put("id", r.getLong("id"));
                result.put("maskedNumber", r.getString("masked_number")); result.put("accountId", r.getLong("account_id")); return result;
            }
        }
    }

    private static String iban(String rib) {
        if (rib == null || !rib.matches("\\d{24}")) return "";
        int remainder = mod97(rib + "221000");
        return "MA" + String.format(Locale.ROOT, "%02d", 98 - remainder) + rib;
    }
    private static int mod97(String digits) {
        int remainder = 0;
        for (int i = 0; i < digits.length(); i++) remainder = (remainder * 10 + digits.charAt(i) - '0') % 97;
        return remainder;
    }
    private static String part(String value, int from, int to) {
        if (value == null || from >= value.length() || from >= to) return "";
        return value.substring(Math.max(0, from), Math.min(value.length(), to));
    }
    private static String lastFour(String value) {
        String digits = Objects.toString(value, "").replaceAll("\\D", "");
        return digits.length() < 4 ? "0000" : digits.substring(digits.length() - 4);
    }
    private static String accountLabel(String type) {
        return switch (Objects.toString(type, "")) {
            case "CURRENT" -> "Compte chèque particulier";
            case "SAVINGS" -> "Compte sur carnet";
            case "PREPAID" -> "Carte prépayée";
            default -> "Compte bancaire";
        };
    }
    private static String reference(String prefix) { return prefix + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT); }
}
