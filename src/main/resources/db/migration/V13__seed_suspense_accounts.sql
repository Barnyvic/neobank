

INSERT INTO ledger_accounts (account_name, account_type, balance, created_at, updated_at)
SELECT 'FUNDING_SUSPENSE', 'LIABILITY', 0.0000, NOW(), NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM ledger_accounts
    WHERE account_name = 'FUNDING_SUSPENSE' AND account_type = 'LIABILITY'
);

INSERT INTO ledger_accounts (account_name, account_type, balance, created_at, updated_at)
SELECT 'WITHDRAWAL_SUSPENSE', 'LIABILITY', 0.0000, NOW(), NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM ledger_accounts
    WHERE account_name = 'WITHDRAWAL_SUSPENSE' AND account_type = 'LIABILITY'
);
