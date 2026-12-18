-- The clew task table for PostgreSQL. clew-task.changelog.yaml applies this
-- script through Liquibase. Without Liquibase, apply it yourself before the application starts:
-- the store never runs DDL. For another table name, replace clew_task and set
-- clew.tasks.jdbc.table-name.
-- Times are epoch milliseconds, and expires_at is created_at + ttl_ms. The JSON columns hold
-- TaskJson text.
CREATE TABLE clew_task (
  task_id             VARCHAR(64)   NOT NULL PRIMARY KEY,
  execution_id        VARCHAR(64)   NOT NULL,
  tool_name           VARCHAR(255)  NOT NULL,
  principal           VARCHAR(1024),
  on_takeover         VARCHAR(16)   NOT NULL,
  created_at          BIGINT        NOT NULL,
  ttl_ms              BIGINT        NOT NULL,
  expires_at          BIGINT        NOT NULL,
  state               VARCHAR(16)   NOT NULL,
  status_message      TEXT,
  last_updated_at     BIGINT        NOT NULL,
  lease_owner         VARCHAR(255),
  lease_expires_at    BIGINT,
  pending_key         VARCHAR(1024),
  pending_request     TEXT,
  input_responses     TEXT,
  arguments           TEXT,
  client_capabilities TEXT,
  outcome             TEXT,
  journal             TEXT NOT NULL
);
CREATE INDEX clew_task_expires_at ON clew_task (expires_at);
