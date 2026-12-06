-- NOVER schema v1.
-- Privacy: no table records connections, IP addresses or traffic. Sessions
-- store only a client label; nodes report aggregate numbers only.

CREATE TABLE users (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    email             text NOT NULL UNIQUE CHECK (email = lower(email) AND length(email) <= 254),
    password_hash     text NOT NULL,
    role              text NOT NULL DEFAULT 'user' CHECK (role IN ('user', 'admin')),
    email_verified_at timestamptz,
    disabled_at       timestamptz,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE sessions (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash   bytea NOT NULL UNIQUE,
    kind         text NOT NULL CHECK (kind IN ('app', 'admin')),
    client_name  text NOT NULL DEFAULT '',
    created_at   timestamptz NOT NULL DEFAULT now(),
    last_used_at timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL
);
CREATE INDEX sessions_user_idx ON sessions (user_id);
CREATE INDEX sessions_expiry_idx ON sessions (expires_at);

CREATE TABLE email_codes (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose    text NOT NULL CHECK (purpose IN ('verify_email', 'reset_password')),
    code_hash  bytea NOT NULL,
    attempts   int NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_at    timestamptz
);
CREATE INDEX email_codes_user_idx ON email_codes (user_id, purpose);

CREATE TABLE plans (
    id          text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9-]{0,31}$'),
    name        text NOT NULL,
    max_devices int NOT NULL CHECK (max_devices BETWEEN 1 AND 100),
    created_at  timestamptz NOT NULL DEFAULT now()
);
INSERT INTO plans (id, name, max_devices) VALUES ('standard', 'NOVER Standard', 5);

-- One subscription row per user. Payments are not integrated yet:
-- administrators grant subscriptions (source = 'manual').
CREATE TABLE subscriptions (
    user_id            uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    plan_id            text NOT NULL REFERENCES plans (id),
    status             text NOT NULL CHECK (status IN ('active', 'canceled')),
    current_period_end timestamptz,
    source             text NOT NULL DEFAULT 'manual',
    note               text NOT NULL DEFAULT '',
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX subscriptions_end_idx ON subscriptions (current_period_end) WHERE status = 'active';

-- Tunnel addresses are derived from ip_index (see store.DeviceAddrs).
CREATE SEQUENCE device_ip_seq START WITH 2 MAXVALUE 4194000;

CREATE TABLE devices (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name       text NOT NULL CHECK (length(name) BETWEEN 1 AND 64),
    platform   text NOT NULL CHECK (platform IN ('windows', 'android', 'linux', 'macos', 'ios', 'other')),
    public_key text NOT NULL UNIQUE,
    ip_index   bigint NOT NULL UNIQUE DEFAULT nextval('device_ip_seq'),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX devices_user_idx ON devices (user_id);

CREATE TABLE servers (
    id                text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9-]{1,31}$'),
    country_code      text NOT NULL CHECK (country_code ~ '^[A-Z]{2}$'),
    country           text NOT NULL,
    city              text NOT NULL,
    endpoint          text NOT NULL,
    public_key        text NOT NULL UNIQUE,
    exit_ipv4         inet,
    exit_ipv6         inet,
    dns               text[] NOT NULL DEFAULT '{}',
    capacity_mbps     int CHECK (capacity_mbps > 0),
    admin_status      text NOT NULL DEFAULT 'active' CHECK (admin_status IN ('active', 'maintenance', 'disabled')),
    node_token_hash   bytea NOT NULL UNIQUE,
    last_heartbeat_at timestamptz,
    node_version      text,
    peers             int,
    active_peers      int,
    connected_peers   int,
    rx_bytes          bigint,
    tx_bytes          bigint,
    load              int CHECK (load BETWEEN 0 AND 100),
    uptime_s          bigint,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE favorites (
    user_id    uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    server_id  text NOT NULL REFERENCES servers (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, server_id)
);

-- Administrator actions (not user activity).
CREATE TABLE audit_log (
    id       bigserial PRIMARY KEY,
    at       timestamptz NOT NULL DEFAULT now(),
    actor_id uuid REFERENCES users (id) ON DELETE SET NULL,
    action   text NOT NULL,
    target   text NOT NULL DEFAULT '',
    detail   text NOT NULL DEFAULT ''
);

-- The node peer list changes whenever devices, subscriptions or account
-- status change; nodes poll with the version as ETag.
CREATE TABLE peerset_state (
    id      int PRIMARY KEY CHECK (id = 1),
    version bigint NOT NULL
);
INSERT INTO peerset_state VALUES (1, 1);

CREATE FUNCTION bump_peerset() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE peerset_state SET version = version + 1 WHERE id = 1;
    RETURN NULL;
END $$;

CREATE TRIGGER devices_peerset AFTER INSERT OR DELETE OR UPDATE OF public_key, ip_index, user_id
    ON devices FOR EACH STATEMENT EXECUTE FUNCTION bump_peerset();
CREATE TRIGGER subscriptions_peerset AFTER INSERT OR UPDATE OR DELETE
    ON subscriptions FOR EACH STATEMENT EXECUTE FUNCTION bump_peerset();
CREATE TRIGGER users_peerset AFTER DELETE OR UPDATE OF disabled_at
    ON users FOR EACH STATEMENT EXECUTE FUNCTION bump_peerset();
