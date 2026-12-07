-- System reserve account required for TOPUP/WITHDRAW double-entry ledger
INSERT IGNORE INTO users (id, phone_number, full_name, password_hash, pin_hash, status)
VALUES (1, '0000000000', 'SYSTEM_USER', '$2a$10$uYvDISDqtjS1r0EEE3jdVOXaV7/9eiVflcEWiFyXpKrhoRKnK4tNW', NULL, 'ACTIVE');

INSERT IGNORE INTO wallets (id, user_id, balance, currency, status, version)
VALUES (1, 1, 1000000000000, 'VND', 'ACTIVE', 0);
