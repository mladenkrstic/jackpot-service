CREATE TABLE jackpot (
    jackpot_id VARCHAR(128) PRIMARY KEY,
    initial_pool DECIMAL(30, 2) NOT NULL,
    balance DECIMAL(30, 2) NOT NULL,
    contribution_policy VARCHAR(32) NOT NULL,
    rate DECIMAL(24, 12),
    min_rate DECIMAL(24, 12),
    decay DECIMAL(24, 12),
    reward_policy VARCHAR(32) NOT NULL,
    chance DECIMAL(24, 12),
    win_limit DECIMAL(30, 2)
);

CREATE TABLE bet (
    bet_id VARCHAR(128) PRIMARY KEY,
    user_id VARCHAR(128) NOT NULL,
    jackpot_id VARCHAR(128) NOT NULL REFERENCES jackpot,
    bet_amount DECIMAL(18, 2) NOT NULL CHECK (bet_amount > 0)
);

-- The immutable bet supplies the owner, pool and stake for both receipts and prizes.
CREATE TABLE contribution (
    bet_id VARCHAR(128) PRIMARY KEY REFERENCES bet,
    amount DECIMAL(18, 2) NOT NULL CHECK (amount >= 0),
    balance_after DECIMAL(30, 2) NOT NULL CHECK (balance_after >= 0),
    created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL
);

CREATE TABLE evaluation (
    bet_id VARCHAR(128) PRIMARY KEY REFERENCES contribution,
    won BOOLEAN NOT NULL,
    UNIQUE (bet_id, won)
);

CREATE TABLE reward (
    bet_id VARCHAR(128) PRIMARY KEY,
    won BOOLEAN DEFAULT TRUE NOT NULL CHECK (won),
    amount DECIMAL(30, 2) NOT NULL CHECK (amount >= 0),
    created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    FOREIGN KEY (bet_id, won) REFERENCES evaluation (bet_id, won)
);
