package ma.bankdirect.dao;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import ma.bankdirect.model.Transaction;
import ma.bankdirect.model.enums.Direction;
import ma.bankdirect.model.enums.TransactionStatus;
import ma.bankdirect.model.enums.TransactionType;

/** SQL operations for transfers and transaction history. Callers own the connection and transaction. */
public final class TransactionRepository {
    public record AccountRow(long id, long customerId, String rib, String currency,
            BigDecimal balance, String status) {}

    public List<AccountRow> lockAccounts(Connection c, long firstId, long secondId) throws SQLException {
        List<AccountRow> accounts = new ArrayList<>();
        long lowerId = Math.min(firstId, secondId);
        long higherId = Math.max(firstId, secondId);
        AccountRow lower = lockAccount(c, lowerId);
        AccountRow higher = lockAccount(c, higherId);
        if (lower != null) accounts.add(lower);
        if (higher != null) accounts.add(higher);
        return accounts;
    }

    private AccountRow lockAccount(Connection c, long accountId) throws SQLException {
        String sql = "SELECT id,customer_id,rib,currency,balance,status FROM accounts WHERE id=? FOR UPDATE";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, accountId);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? new AccountRow(r.getLong("id"), r.getLong("customer_id"),
                        r.getString("rib"), r.getString("currency"),
                        r.getBigDecimal("balance"), r.getString("status")) : null;
            }
        }
    }

    public Optional<Long> findAccountIdByRib(Connection c, String rib) throws SQLException {
        String sql = "SELECT id FROM accounts WHERE rib=?";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, rib);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? Optional.of(r.getLong("id")) : Optional.empty();
            }
        }
    }

    public void insertFraudAlert(Connection c, long customerId, long fromAccountId, long toAccountId,
                                 BigDecimal amount, double probability, String reason,
                                 LocalDateTime createdAt) throws SQLException {
        String sql = "INSERT INTO fraud_alerts(customer_id,from_account_id,to_account_id,amount,"
                + "probability,reason,created_at) VALUES (?,?,?,?,?,?,?)";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            s.setLong(2, fromAccountId);
            s.setLong(3, toAccountId);
            s.setBigDecimal(4, amount);
            s.setDouble(5, probability);
            s.setString(6, reason);
            s.setTimestamp(7, Timestamp.valueOf(createdAt));
            s.executeUpdate();
        }
    }

    public void updateBalance(Connection c, long accountId, BigDecimal balance) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("UPDATE accounts SET balance=? WHERE id=?")) {
            s.setBigDecimal(1, balance);
            s.setLong(2, accountId);
            if (s.executeUpdate() != 1) {
                throw new SQLException("Expected exactly one account balance update");
            }
        }
    }

    public void insert(Connection c, Transaction transaction) throws SQLException {
        String sql = "INSERT INTO transactions(account_id,type,direction,amount,balance_after,label,"
                + "reference,counterpart_rib,status,created_at) VALUES (?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, transaction.getAccountId());
            s.setString(2, transaction.getType().name());
            s.setString(3, transaction.getDirection().name());
            s.setBigDecimal(4, transaction.getAmount());
            s.setBigDecimal(5, transaction.getBalanceAfter());
            s.setString(6, transaction.getLabel());
            s.setString(7, transaction.getReference());
            s.setString(8, transaction.getCounterpartRib());
            s.setString(9, transaction.getStatus().name());
            s.setTimestamp(10, Timestamp.valueOf(transaction.getCreatedAt()));
            s.executeUpdate();
        }
    }

    public List<Transaction> listForCustomer(Connection c, long customerId) throws SQLException {
        String sql = "SELECT t.id,t.account_id,t.type,t.direction,t.amount,t.balance_after,t.label,"
                + "t.reference,t.counterpart_rib,t.status,t.created_at "
                + "FROM transactions t JOIN accounts a ON a.id=t.account_id "
                + "WHERE a.customer_id=? ORDER BY t.created_at DESC,t.id DESC";
        List<Transaction> transactions = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    Timestamp createdAt = r.getTimestamp("created_at");
                    transactions.add(new Transaction(r.getLong("id"), r.getLong("account_id"),
                            TransactionType.valueOf(r.getString("type")),
                            Direction.valueOf(r.getString("direction")),
                            r.getBigDecimal("amount"), r.getBigDecimal("balance_after"),
                            r.getString("label"), r.getString("reference"),
                            r.getString("counterpart_rib"),
                            TransactionStatus.valueOf(r.getString("status")),
                            createdAt == null ? null : createdAt.toLocalDateTime()));
                }
            }
        }
        return transactions;
    }

    public long countForCustomer(Connection c, long customerId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id=t.account_id "
                + "WHERE a.customer_id=?";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new SQLException("Transaction count query returned no result");
                return r.getLong(1);
            }
        }
    }

    public List<Transaction> listForCustomer(Connection c, long customerId, int pageSize, long offset)
            throws SQLException {
        String sql = "SELECT t.id,t.account_id,t.type,t.direction,t.amount,t.balance_after,t.label,"
                + "t.reference,t.counterpart_rib,t.status,t.created_at "
                + "FROM transactions t JOIN accounts a ON a.id=t.account_id "
                + "WHERE a.customer_id=? ORDER BY t.created_at DESC,t.id DESC LIMIT ? OFFSET ?";
        List<Transaction> transactions = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, customerId);
            s.setInt(2, pageSize);
            s.setLong(3, offset);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    Timestamp createdAt = r.getTimestamp("created_at");
                    transactions.add(new Transaction(r.getLong("id"), r.getLong("account_id"),
                            TransactionType.valueOf(r.getString("type")),
                            Direction.valueOf(r.getString("direction")),
                            r.getBigDecimal("amount"), r.getBigDecimal("balance_after"),
                            r.getString("label"), r.getString("reference"),
                            r.getString("counterpart_rib"),
                            TransactionStatus.valueOf(r.getString("status")),
                            createdAt == null ? null : createdAt.toLocalDateTime()));
                }
            }
        }
        return transactions;
    }
}
