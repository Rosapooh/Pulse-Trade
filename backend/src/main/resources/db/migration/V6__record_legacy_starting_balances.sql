-- Accounts used to start with free funds (100,000 USD, 1 BTC, 10 ETH) that were never stored.
-- New accounts now start empty and are funded by deposits, so for accounts that already placed
-- orders those old funds are recorded here as deposits; otherwise their balances, rebuilt from
-- trades alone, would go negative. Accounts created from now on get nothing for free.
-- (market-maker is the house liquidity account and is never balance-tracked.)
INSERT INTO deposits (account_id, asset, amount, created_at)
SELECT a.account_id, f.asset, f.amount, CURRENT_TIMESTAMP
FROM (SELECT DISTINCT account_id FROM orders WHERE account_id <> 'market-maker') a
CROSS JOIN (
    SELECT 'USD' AS asset, CAST(100000 AS NUMERIC(38, 18)) AS amount
    UNION ALL SELECT 'BTC', CAST(1 AS NUMERIC(38, 18))
    UNION ALL SELECT 'ETH', CAST(10 AS NUMERIC(38, 18))
) f;
