-- Write-ahead journal of engine input: the source of truth for recovery.
-- One row per command, gap-free sequence per symbol. Prices in ticks, quantities in lots.
CREATE TABLE command_journal (
    symbol         VARCHAR(32)  NOT NULL,
    seq            BIGINT       NOT NULL,
    ts             BIGINT       NOT NULL,   -- engine time (epoch ms) used for all events of this command
    command_type   VARCHAR(8)   NOT NULL,   -- PLACE | CANCEL
    order_id       BIGINT       NOT NULL,
    -- PLACE only:
    account_id     VARCHAR(64),
    side           VARCHAR(4),
    order_type     VARCHAR(8),
    time_in_force  VARCHAR(4),
    price          BIGINT,
    quantity       BIGINT,
    order_ts       BIGINT,
    CONSTRAINT pk_command_journal PRIMARY KEY (symbol, seq),
    CONSTRAINT ck_command_type CHECK (command_type IN ('PLACE', 'CANCEL'))
);

CREATE INDEX ix_command_journal_order_id ON command_journal (order_id);
