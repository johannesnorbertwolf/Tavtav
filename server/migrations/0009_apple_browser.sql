-- Apple form_post for Android. Never return the authorization code to a browser.
CREATE TABLE apple_signin_attempts (
    state TEXT PRIMARY KEY,
    nonce_hash TEXT NOT NULL,
    ticket_hash TEXT,
    code TEXT,
    expires_at INTEGER NOT NULL
);
CREATE INDEX apple_signin_expiry ON apple_signin_attempts(expires_at);

-- Web and native grants are revoked with different Apple client IDs.
CREATE TABLE apple_web_grants (
    account_id TEXT PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
    client_id TEXT NOT NULL,
    refresh_token TEXT NOT NULL
);
