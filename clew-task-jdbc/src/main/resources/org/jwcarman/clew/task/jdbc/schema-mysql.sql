-- The clew task table for MySQL 8. clew-task.changelog.yaml applies this
-- script through Liquibase. Without Liquibase, apply it yourself before the application starts:
-- the store never runs DDL. For another table name, replace clew_task and set
-- clew.tasks.jdbc.table-name.
-- Times are epoch milliseconds, and expires_at is created_at + ttl_ms. The JSON columns hold
-- TaskJson text.
-- The binary collation makes IDs, principals and keys compare exactly, as on the other
-- databases, rather than ignoring case and accents.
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
  status_message      LONGTEXT,
  last_updated_at     BIGINT        NOT NULL,
  lease_owner         VARCHAR(255),
  lease_expires_at    BIGINT,
  pending_key         VARCHAR(1024),
  pending_request     LONGTEXT,
  input_responses     LONGTEXT,
  arguments           LONGTEXT,
  client_capabilities LONGTEXT,
  outcome             LONGTEXT,
  journal             LONGTEXT NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
CREATE INDEX clew_task_expires_at ON clew_task (expires_at);
