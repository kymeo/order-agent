CREATE TABLE graph_checkpoints (
    thread_id    TEXT PRIMARY KEY,
    ticket_id    TEXT NOT NULL,
    user_id      TEXT NOT NULL,
    order_id     TEXT,
    shop_id      TEXT,
    status       TEXT NOT NULL,
    approval_id  TEXT,
    state_json   JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_graph_checkpoints_status ON graph_checkpoints (status, updated_at);

CREATE TABLE thread_events (
    id          BIGSERIAL PRIMARY KEY,
    thread_id   TEXT NOT NULL,
    event_json  JSONB NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_thread_events_thread ON thread_events (thread_id, id);
