-- clew's task table for PostgreSQL, which clew-task-jdbc's JdbcTaskStore reads and writes.
-- clew never runs this script: apply it with Flyway, Liquibase, spring.sql.init or by hand
-- before the application starts. It creates only what is missing, so it can run on every
-- startup (spring.sql.init.mode=always).
--
-- Another table name: replace clew_task throughout, index names included, and set
-- clew.tasks.jdbc.table-name to the same name. Use letters, digits and underscore only.
--
-- Times are epoch milliseconds, and expires_at is created_at + ttl_ms. The JSON columns hold
-- the task's JSON text. owner_hash is the lowercase hex SHA-256 of the owner's UTF-8 bytes, null
-- for the anonymous owner: an owner is up to 1024 characters, too long for an index key on MySQL
-- and MariaDB, so one owner's count looks rows up by the hash and then compares the owner.
--
-- Indexes: clew_task_expires_at serves the expiry sweep, clew_task_active the count of active
-- tasks (working and input-required, not yet expired), and clew_task_owner one owner's count.
CREATE TABLE IF NOT EXISTS clew_task (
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
  lease_token         VARCHAR(32),
  attempts            INT           NOT NULL,
  pending_key         VARCHAR(1024),
  pending_request     TEXT,
  input_responses     TEXT,
  arguments           TEXT,
  client_capabilities TEXT,
  outcome             TEXT,
  journal             TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS clew_task_expires_at ON clew_task (expires_at);
CREATE INDEX IF NOT EXISTS clew_task_active ON clew_task (state, expires_at);
CREATE INDEX IF NOT EXISTS clew_task_owner ON clew_task (owner_hash, state, expires_at);
