-- Remove duplicate ledger accounts created by concurrent getOrCreateSystemAccount calls.
-- Keeps the oldest row per (account_name, account_type); only drops unused duplicates.
DELETE FROM ledger_accounts la
WHERE la.id IN (
    SELECT id FROM (
        SELECT id,
               ROW_NUMBER() OVER (PARTITION BY account_name, account_type ORDER BY id) AS rn
        FROM ledger_accounts
    ) ranked
    WHERE rn > 1
)
AND NOT EXISTS (
    SELECT 1 FROM ledger_entries le WHERE le.ledger_account_id = la.id
);

CREATE UNIQUE INDEX idx_ledger_accounts_name_type ON ledger_accounts (account_name, account_type);

INSERT INTO ledger_accounts (account_name, account_type, balance, created_at, updated_at)
SELECT 'PAYSTACK_LIABILITY', 'LIABILITY', 0.0000, NOW(), NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM ledger_accounts
    WHERE account_name = 'PAYSTACK_LIABILITY' AND account_type = 'LIABILITY'
);
