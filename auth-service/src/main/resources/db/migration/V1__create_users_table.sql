CREATE TABLE users
(
    id            VARCHAR(36)                 NOT NULL,
    username      VARCHAR(100)                NOT NULL,
    password_hash VARCHAR(100)                NOT NULL,
    role          VARCHAR(20)                 NOT NULL,
    enabled       BOOLEAN                     NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    updated_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_users PRIMARY KEY (id),
    CONSTRAINT uk_users_username UNIQUE (username)
);
