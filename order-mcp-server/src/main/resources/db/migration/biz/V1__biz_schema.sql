-- Order after-sales business schema owned by order-mcp-server.
-- Contract source: docs/CONTRACTS.md section 2. Money is always BIGINT integer cents (RMB fen).

CREATE TABLE shop_policy_rules (
    shop_id                          VARCHAR(16) NOT NULL,
    policy_version                   VARCHAR(24) NOT NULL,
    effective_date                   DATE        NOT NULL,
    expiry_date                      DATE,
    standard_return_days             INTEGER     NOT NULL CHECK (standard_return_days > 0),
    vip_return_days                  INTEGER     NOT NULL CHECK (vip_return_days >= standard_return_days),
    hard_max_days                    INTEGER     NOT NULL CHECK (hard_max_days >= vip_return_days),
    fast_auto_max_cents              BIGINT      NOT NULL CHECK (fast_auto_max_cents > 0),
    audited_auto_max_cents           BIGINT      NOT NULL CHECK (audited_auto_max_cents >= fast_auto_max_cents),
    non_returnable_categories        TEXT[]      NOT NULL DEFAULT '{}',
    opened_non_returnable_categories TEXT[]      NOT NULL DEFAULT '{}',
    PRIMARY KEY (shop_id, policy_version),
    CHECK (expiry_date IS NULL OR expiry_date > effective_date)
);

CREATE TABLE orders (
    order_id              VARCHAR(32)  PRIMARY KEY,
    shop_id               VARCHAR(16)  NOT NULL,
    user_id               VARCHAR(32)  NOT NULL,
    item_name             VARCHAR(128) NOT NULL,
    category              VARCHAR(32)  NOT NULL,
    paid_amount_cents     BIGINT       NOT NULL CHECK (paid_amount_cents > 0),
    refunded_amount_cents BIGINT       NOT NULL DEFAULT 0
                          CHECK (refunded_amount_cents >= 0 AND refunded_amount_cents <= paid_amount_cents),
    status                VARCHAR(24)  NOT NULL
                          CHECK (status IN ('PAID','SHIPPED','DELIVERED','REFUND_PENDING','PARTIAL_REFUNDED','REFUNDED','CLOSED')),
    order_date            DATE         NOT NULL,
    delivered_date        DATE,
    vip_member            BOOLEAN      NOT NULL DEFAULT FALSE,
    high_risk_flag        BOOLEAN      NOT NULL DEFAULT FALSE,
    opened_package        BOOLEAN      NOT NULL DEFAULT FALSE,
    shipping_address      TEXT         NOT NULL,
    tracking_no           VARCHAR(32),
    logistics_status      VARCHAR(64),
    version               BIGINT       NOT NULL DEFAULT 0 CHECK (version >= 0),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (delivered_date IS NULL OR delivered_date >= order_date)
);

CREATE INDEX idx_orders_shop_status ON orders (shop_id, status);
CREATE INDEX idx_orders_user ON orders (user_id);

CREATE TABLE refund_records (
    refund_id         VARCHAR(40) PRIMARY KEY,
    operation_id      VARCHAR(64) NOT NULL UNIQUE,
    ticket_id         VARCHAR(40) NOT NULL,
    order_id          VARCHAR(32) NOT NULL REFERENCES orders (order_id),
    amount_cents      BIGINT      NOT NULL CHECK (amount_cents > 0),
    status            VARCHAR(24) NOT NULL
                      CHECK (status IN ('PENDING_APPROVAL','PROCESSING','SUCCEEDED','REJECTED','FAILED','CANCELLED')),
    prev_order_status VARCHAR(24) NOT NULL
                      CHECK (prev_order_status IN ('PAID','SHIPPED','DELIVERED','REFUND_PENDING','PARTIAL_REFUNDED','REFUNDED','CLOSED')),
    rule_code         VARCHAR(64) NOT NULL,
    reason            TEXT,
    approval_id       VARCHAR(40),
    approved_by       VARCHAR(32),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_refund_records_order ON refund_records (order_id);
CREATE INDEX idx_refund_records_ticket ON refund_records (ticket_id);

CREATE TABLE tool_execution_ledger (
    operation_id  VARCHAR(64) PRIMARY KEY,
    ticket_id     VARCHAR(40) NOT NULL,
    order_id      VARCHAR(32) NOT NULL,
    action        VARCHAR(64) NOT NULL,
    status        VARCHAR(16) NOT NULL CHECK (status IN ('IN_PROGRESS','SUCCEEDED','REJECTED','FAILED')),
    request_json  JSONB       NOT NULL,
    response_json JSONB,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_ledger_order ON tool_execution_ledger (order_id);
CREATE INDEX idx_ledger_ticket ON tool_execution_ledger (ticket_id);

CREATE TABLE payment_transactions (
    txn_id       VARCHAR(40) PRIMARY KEY,
    refund_id    VARCHAR(40) NOT NULL UNIQUE REFERENCES refund_records (refund_id),
    operation_id VARCHAR(64) NOT NULL UNIQUE,
    amount_cents BIGINT      NOT NULL CHECK (amount_cents > 0),
    status       VARCHAR(16) NOT NULL CHECK (status IN ('PENDING','SUCCEEDED','FAILED')),
    attempts     INTEGER     NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE buyer_wallets (
    user_id       VARCHAR(32) PRIMARY KEY,
    balance_cents BIGINT      NOT NULL DEFAULT 0 CHECK (balance_cents >= 0),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE after_sales_tickets (
    ticket_id  VARCHAR(40) PRIMARY KEY,
    order_id   VARCHAR(32) NOT NULL REFERENCES orders (order_id),
    user_id    VARCHAR(32) NOT NULL,
    shop_id    VARCHAR(16) NOT NULL,
    type       VARCHAR(32) NOT NULL,
    status     VARCHAR(24) NOT NULL CHECK (status IN ('OPEN','WAITING_APPROVAL','RESOLVED','REJECTED','CANCELLED')),
    summary    TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_tickets_order ON after_sales_tickets (order_id);

CREATE TABLE approval_tasks (
    approval_id            VARCHAR(40) PRIMARY KEY,
    thread_id              VARCHAR(64) NOT NULL,
    ticket_id              VARCHAR(40) NOT NULL,
    order_id               VARCHAR(32) NOT NULL REFERENCES orders (order_id),
    shop_id                VARCHAR(16) NOT NULL,
    requested_amount_cents BIGINT      NOT NULL CHECK (requested_amount_cents > 0),
    approved_amount_cents  BIGINT      CHECK (approved_amount_cents IS NULL
                                               OR (approved_amount_cents > 0 AND approved_amount_cents <= requested_amount_cents)),
    rule_code              VARCHAR(64) NOT NULL,
    reason                 TEXT,
    status                 VARCHAR(24) NOT NULL
                           CHECK (status IN ('PENDING','APPROVED','MODIFIED_AND_APPROVED','REJECTED','CANCELLED')),
    supervisor_id          VARCHAR(32),
    supervisor_comment     TEXT,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at             TIMESTAMPTZ
);

CREATE INDEX idx_approval_tasks_status ON approval_tasks (status, thread_id);
CREATE INDEX idx_approval_tasks_ticket ON approval_tasks (ticket_id);

CREATE TABLE refund_callback_dlq (
    id           BIGSERIAL   PRIMARY KEY,
    operation_id VARCHAR(64) NOT NULL,
    payload_json JSONB       NOT NULL,
    last_error   TEXT,
    attempts     INTEGER     NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_dlq_operation ON refund_callback_dlq (operation_id);
