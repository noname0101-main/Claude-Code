-- NOVER schema v3: selling subscriptions.
-- Plans get a price, redeemable codes give time on a plan, Stripe handles
-- card payments, administrators get two-step sign-in and customers a web
-- panel (session kind 'web').

-- Prices are in the smallest unit of the currency (øre), VAT included.
ALTER TABLE plans
    ADD COLUMN price_minor      int CHECK (price_minor IS NULL OR price_minor BETWEEN 100 AND 100000000),
    ADD COLUMN currency         text NOT NULL DEFAULT 'dkk' CHECK (currency ~ '^[a-z]{3}$'),
    ADD COLUMN billing_interval text CHECK (billing_interval IN ('month', 'year')),
    ADD COLUMN for_sale         boolean NOT NULL DEFAULT false,
    ADD COLUMN sort             int NOT NULL DEFAULT 0,
    ADD COLUMN updated_at       timestamptz NOT NULL DEFAULT now(),
    ADD CONSTRAINT plans_name_len CHECK (length(name) BETWEEN 1 AND 64),
    ADD CONSTRAINT plans_for_sale_priced CHECK (NOT for_sale OR (price_minor IS NOT NULL AND billing_interval IS NOT NULL));

INSERT INTO plans (id, name, max_devices, price_minor, billing_interval, for_sale, sort) VALUES
    ('maaned', 'NOVER 1 måned', 5, 4900, 'month', true, 1),
    ('aar', 'NOVER 12 måneder', 5, 44900, 'year', true, 2)
ON CONFLICT (id) DO NOTHING;

-- Stripe state of a subscription with source = 'stripe'. renews_at is
-- the end of the paid period; current_period_end (which decides access)
-- adds a short grace period for renewals.
ALTER TABLE subscriptions
    ADD COLUMN stripe_subscription_id text UNIQUE,
    ADD COLUMN stripe_status          text,
    ADD COLUMN cancel_at_period_end   boolean NOT NULL DEFAULT false,
    ADD COLUMN renews_at              timestamptz;

CREATE TABLE stripe_customers (
    user_id     uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    customer_id text NOT NULL UNIQUE,
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- Paid invoices, for the admin dashboard. Stripe keeps the accounting
-- record; a deleted account leaves its payments without a user.
CREATE TABLE payments (
    id                bigserial PRIMARY KEY,
    user_id           uuid REFERENCES users (id) ON DELETE SET NULL,
    stripe_invoice_id text NOT NULL UNIQUE,
    plan_id           text,
    amount_minor      bigint NOT NULL,
    currency          text NOT NULL,
    paid_at           timestamptz NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX payments_paid_idx ON payments (paid_at);

-- Webhook events already handled (Stripe may deliver one more than once).
CREATE TABLE stripe_events (
    id          text PRIMARY KEY,
    type        text NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now()
);

-- Redeemable codes. Only a hash of each code is kept; the administrator
-- sees the codes once, when they are made. hint is the last four
-- characters, to find a code again.
CREATE TABLE code_batches (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    plan_id    text NOT NULL REFERENCES plans (id),
    days       int NOT NULL CHECK (days BETWEEN 1 AND 3660),
    note       text NOT NULL DEFAULT '' CHECK (length(note) <= 200),
    expires_at timestamptz,
    created_by uuid REFERENCES users (id) ON DELETE SET NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE codes (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    batch_id    uuid NOT NULL REFERENCES code_batches (id) ON DELETE CASCADE,
    code_hash   bytea NOT NULL UNIQUE,
    hint        text NOT NULL,
    redeemed_by uuid REFERENCES users (id) ON DELETE SET NULL,
    redeemed_at timestamptz,
    disabled_at timestamptz
);
CREATE INDEX codes_batch_idx ON codes (batch_id);

-- Two-step sign-in (TOTP, RFC 6238) for administrators. last_step stops a
-- code from being used twice.
ALTER TABLE users
    ADD COLUMN totp_secret    bytea,
    ADD COLUMN totp_last_step bigint;

ALTER TABLE sessions DROP CONSTRAINT sessions_kind_check;
ALTER TABLE sessions ADD CONSTRAINT sessions_kind_check CHECK (kind IN ('app', 'admin', 'web'));

-- Settings an administrator changes in the dashboard. A missing key means
-- the default (for free_access: NOVER_FREE_ACCESS).
CREATE TABLE settings (
    key        text PRIMARY KEY CHECK (key ~ '^[a-z_]{1,40}$'),
    value      text NOT NULL CHECK (length(value) <= 500),
    updated_at timestamptz NOT NULL DEFAULT now()
);
