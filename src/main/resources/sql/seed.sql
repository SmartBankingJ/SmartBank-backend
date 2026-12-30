USE bankdirect;

-- Client de test (Karim Alami)
INSERT INTO customers (id, first_name, last_name, cin, email, phone, address, gender, birth_date, city_pop, latitude, longitude, merchant_category)
VALUES (1, 'Karim', 'Alami', 'BE123456', 'karim.alami@email.ma', '0661001122', 'Casablanca, Bd d''Anfa', 'M', '1992-05-14', 3359818, 33.5731, -7.5898, 'misc_pos')
ON DUPLICATE KEY UPDATE
    gender=VALUES(gender), birth_date=VALUES(birth_date), city_pop=VALUES(city_pop),
    latitude=VALUES(latitude), longitude=VALUES(longitude), merchant_category=VALUES(merchant_category);

-- Clients destinataires de test (virement normal Casablanca & virement suspect Paris)
INSERT INTO customers (id, first_name, last_name, cin, email, phone, address, gender, birth_date, city_pop, latitude, longitude, merchant_category)
VALUES
    (2, 'Fatima Zahra', 'Benali', 'BE654321', 'fatima.benali@email.ma', '0662002233', 'Casablanca, Maarif', 'F', '1990-08-20', 3359818, 33.5800, -7.6000, 'grocery_pos'),
    (3, 'Boutique Net', 'Paris', 'FR998877', 'contact@boutiquenet.fr', '+33140001122', 'Paris, Rue de Rivoli', 'F', '1985-03-15', 2161000, 48.8566, 2.3522, 'shopping_net')
ON DUPLICATE KEY UPDATE
    gender=VALUES(gender), birth_date=VALUES(birth_date), city_pop=VALUES(city_pop),
    latitude=VALUES(latitude), longitude=VALUES(longitude), merchant_category=VALUES(merchant_category);

INSERT INTO advisors (id, full_name, phone, email)
VALUES (1, 'Mme Malika Ezzakri', '+212 522-001122', 'm.ezzakri@bmcedirect.ma')
ON DUPLICATE KEY UPDATE id=id;

UPDATE customers SET advisor_id=1 WHERE id=1 AND advisor_id IS NULL;

-- Authentication user is created explicitly by DatabaseSetup --init-demo.
-- Its temporary password comes from SMARTBANK_DEMO_PASSWORD and is hashed in Java.
-- Never insert a plaintext password into password_hash.

-- Comptes de démonstration (Karim + 2 destinataires externes)
INSERT INTO accounts (id, customer_id, rib, type, currency, balance, status, opened_at)
VALUES
 (1, 1, '011780000012345678901234', 'CURRENT', 'MAD', 24500.00, 'ACTIVE', NOW()),
 (2, 1, '011780000098765432109876', 'SAVINGS', 'MAD', 120000.00, 'ACTIVE', NOW()),
 (3, 2, '225780000055443322110099', 'CURRENT', 'MAD', 5000.00, 'ACTIVE', NOW()),
 (4, 3, '333780000011223344556677', 'CURRENT', 'MAD', 1000.00, 'ACTIVE', NOW())
ON DUPLICATE KEY UPDATE id=id;

-- Historical demo activity shown on the customer dashboard.
INSERT INTO transactions (id, account_id, type, direction, amount, balance_after, label, reference, counterpart_rib, status, created_at)
VALUES
    (1, 1, 'BENEFICIARY_TRANSFER', 'DEBIT', 500.00, 24500.00, 'Virement vers Fatima Zahra Benali', 'DEMO-VIR-0001', '225780000055443322110099', 'COMPLETED', NOW()),
    (2, 1, 'BENEFICIARY_TRANSFER', 'DEBIT', 1200.00, 25000.00, 'Virement vers bénéficiaire', 'DEMO-VIR-0002', '225780000055443322110099', 'COMPLETED', DATE_SUB(NOW(), INTERVAL 1 HOUR)),
    (3, 1, 'BILL_PAYMENT', 'DEBIT', 350.00, 26200.00, 'Paiement par carte 47791', 'DEMO-CARD-0003', NULL, 'COMPLETED', DATE_SUB(NOW(), INTERVAL 1 DAY))
ON DUPLICATE KEY UPDATE id=id;

-- Bénéficiaire enregistré
INSERT INTO beneficiaries (id, customer_id, full_name, rib, bank_name, created_at)
VALUES (1, 1, 'Fatima Zahra Benali', '225780000055443322110099', 'Attijariwafa Bank', NOW())
ON DUPLICATE KEY UPDATE id=id;
