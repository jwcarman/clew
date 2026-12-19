CREATE TABLE clew_task (
  task_id             VARCHAR(64)   NOT NULL PRIMARY KEY,
  execution_id        VARCHAR(64)   NOT NULL,
  tool_name           VARCHAR(255)  NOT NULL,
  owner               VARCHAR(1024),
  owner_hash          CHAR(64),
  attributes          TEXT NOT NULL,
  on_takeover         VARCHAR(16)   NOT NULL,
  created_at          BIGINT        NOT NULL,
  ttl_ms              BIGINT        NOT NULL,
  expires_at          BIGINT        NOT NULL,
  state               VARCHAR(16)   NOT NULL,
  status_message      TEXT,
  last_updated_at     BIGINT        NOT NULL,
  lease_owner         VARCHAR(255),
  lease_expires_at    BIGINT,
  attempts            INT           NOT NULL,
  pending_key         VARCHAR(1024),
  pending_request     TEXT,
  input_responses     TEXT,
  arguments           TEXT,
  client_capabilities TEXT,
  outcome             TEXT,
  journal             TEXT NOT NULL
);
CREATE INDEX clew_task_expires_at ON clew_task (expires_at);
CREATE INDEX clew_task_active ON clew_task (state, expires_at);
CREATE INDEX clew_task_owner ON clew_task (owner_hash, state, expires_at);
