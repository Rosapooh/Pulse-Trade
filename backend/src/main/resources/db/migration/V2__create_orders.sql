-- Order history (projection of engine events, written asynchronously). Rebuildable from the journal.
CREATE TABLE orders (
    order_id         BIGINT                   NOT NULL,
    account_id       VARCHAR(64)              NOT NULL,
    symbol           VARCHAR(32)              NOT NULL,
    side             VARCHAR(4)               NOT NULL,
    order_type       VARCHAR(8)               NOT NULL,
    time_in_force    VARCHAR(4)               NOT NULL,
    price            BIGINT                   NOT NULL,   -- ticks; 0 for MARKET
    quantity         BIGINT                   NOT NULL,   -- lots
    filled_quantity  BIGINT                   NOT NULL,
    filled_value     BIGINT                   NOT NULL,   -- sum(fill price ticks * fill lots)
    status           VARCHAR(20)              NOT NULL,
    cancel_reason    VARCHAR(32),
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_orders PRIMARY KEY (order_id)
);

CREATE INDEX ix_orders_account ON orders (account_id, order_id);
