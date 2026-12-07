-- Trade history (projection, written asynchronously). Trade ids are unique per symbol.
CREATE TABLE trades (
    symbol          VARCHAR(32)              NOT NULL,
    trade_id        BIGINT                   NOT NULL,
    price           BIGINT                   NOT NULL,   -- ticks
    quantity        BIGINT                   NOT NULL,   -- lots
    maker_order_id  BIGINT                   NOT NULL,
    taker_order_id  BIGINT                   NOT NULL,
    taker_side      VARCHAR(4)               NOT NULL,
    executed_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_trades PRIMARY KEY (symbol, trade_id)
);
