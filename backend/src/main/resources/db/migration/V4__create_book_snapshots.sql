-- Periodic engine snapshots (JSON) so recovery only replays the journal tail after seq.
CREATE TABLE book_snapshots (
    symbol      VARCHAR(32)              NOT NULL,
    seq         BIGINT                   NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    payload     TEXT                     NOT NULL,
    CONSTRAINT pk_book_snapshots PRIMARY KEY (symbol, seq)
);
