-- Traders who signed up on the website (or got a guest account). Usernames are lowercase and are
-- also the trading account id. Passwords are stored only as {bcrypt} hashes.
CREATE TABLE users (
    username       VARCHAR(32)              NOT NULL,
    password_hash  VARCHAR(100)             NOT NULL,
    guest          BOOLEAN                  NOT NULL,
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_users PRIMARY KEY (username)
);
