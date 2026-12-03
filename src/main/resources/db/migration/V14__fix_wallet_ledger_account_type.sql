-- Wallet ledger accounts were created as ASSET (debit-normal), which inverted every posting:
-- credits (deposits, incoming transfers) decreased balances and debits increased them.
-- Customer balances are liabilities of the bank (credit-normal). Re-type the accounts and flip the
-- stored balances so each wallet keeps the value it was meant to hold.
UPDATE ledger_accounts
SET account_type = 'LIABILITY',
    balance = -balance,
    updated_at = NOW()
WHERE wallet_id IS NOT NULL
  AND account_type = 'ASSET';
