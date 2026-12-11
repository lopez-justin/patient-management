CREATE TABLE refresh_tokens
(
    id                   VARCHAR(36)                 NOT NULL,
    token_hash           VARCHAR(64)                 NOT NULL,
    user_id              VARCHAR(36)                 NOT NULL,
    family_id            VARCHAR(36)                 NOT NULL,
    expires_at           TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    revoked              BOOLEAN                     NOT NULL DEFAULT FALSE,
    replaced_by_token_id VARCHAR(36),
    created_at           TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_refresh_tokens PRIMARY KEY (id),
    CONSTRAINT uk_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_tokens_user FOREIGN KEY (user_id) REFERENCES users (id)
);
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);
CREATE INDEX ix_refresh_tokens_user ON refresh_tokens (user_id);
