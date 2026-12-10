package ma.bankdirect.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Additive, repeatable schema for the local customer Menu feature. */
public final class ProductsSchema {
    private ProductsSchema() {}

    public static void migrate(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.executeUpdate("CREATE TABLE IF NOT EXISTS product_cards ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY, customer_id BIGINT NOT NULL, account_id BIGINT NOT NULL, "
                    + "masked_number VARCHAR(24) NOT NULL, blocked BOOLEAN NOT NULL DEFAULT TRUE, "
                    + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "UNIQUE KEY uq_product_card_customer_account(customer_id,account_id), "
                    + "FOREIGN KEY(customer_id) REFERENCES customers(id) ON DELETE CASCADE, "
                    + "FOREIGN KEY(account_id) REFERENCES accounts(id) ON DELETE CASCADE)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS product_card_options ("
                    + "card_id BIGINT NOT NULL, option_key VARCHAR(50) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "PRIMARY KEY(card_id,option_key), FOREIGN KEY(card_id) REFERENCES product_cards(id) ON DELETE CASCADE)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS product_card_limits ("
                    + "card_id BIGINT NOT NULL, limit_key VARCHAR(50) NOT NULL, amount INT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY(card_id,limit_key), FOREIGN KEY(card_id) REFERENCES product_cards(id) ON DELETE CASCADE)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS product_opposition_requests ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY, customer_id BIGINT NOT NULL, card_id BIGINT NOT NULL, "
                    + "incident_type VARCHAR(30) NOT NULL, secret_lost BOOLEAN NOT NULL, incident_date DATE NOT NULL, "
                    + "incident_time TIME NOT NULL, city VARCHAR(100) NOT NULL DEFAULT '', country VARCHAR(100) NOT NULL, "
                    + "reference VARCHAR(40) NOT NULL UNIQUE, status VARCHAR(30) NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "FOREIGN KEY(customer_id) REFERENCES customers(id) ON DELETE CASCADE, "
                    + "FOREIGN KEY(card_id) REFERENCES product_cards(id) ON DELETE CASCADE)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS product_checkbook_requests ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY, customer_id BIGINT NOT NULL, account_id BIGINT NOT NULL, "
                    + "cheque_type VARCHAR(20) NOT NULL, cheque_count INT NOT NULL, status VARCHAR(30) NOT NULL, "
                    + "reference VARCHAR(40) NOT NULL UNIQUE, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "FOREIGN KEY(customer_id) REFERENCES customers(id) ON DELETE CASCADE, "
                    + "FOREIGN KEY(account_id) REFERENCES accounts(id) ON DELETE CASCADE)");
        }
    }
}
