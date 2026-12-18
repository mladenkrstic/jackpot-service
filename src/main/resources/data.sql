INSERT INTO jackpot (jackpot_id, initial_pool, balance, contribution_policy, rate, min_rate, decay,
                     reward_policy, chance, win_limit) VALUES
    ('always-win',  1000, 1000, 'FIXED',  5, NULL, NULL, 'FIXED', 100, NULL),
    ('always-lose', 1000, 1000, 'FIXED',  5, NULL, NULL, 'FIXED',   0, NULL),
    ('classic',     1000, 1000, 'FIXED',  5, NULL, NULL, 'FIXED',   1, NULL),
    ('progressive', 1000, 1000, 'LINEAR', 10, 2,   0.01, 'LINEAR',  2, 2000),
    ('rising-odds', 1000, 1000, 'FIXED',  5, NULL, NULL, 'LINEAR',  0, 2000),
    ('falling-rate', 500,  500, 'LINEAR', 10, 2,   0.01, 'FIXED',   1, NULL);
