-- clew's task table for MariaDB 10.6 or later, which clew-task-jdbc's JdbcTaskStore reads
-- and writes. clew never runs this script: apply it with Flyway, Liquibase, spring.sql.init
-- or by hand before the application starts. It does nothing if the table exists, so it can run
-- on every startup (spring.sql.init.mode=always), but it does not add an index to an existing
-- table.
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
--
-- The table uses utf8mb4_nopad_bin (MariaDB 10.2 or later), which compares byte for byte
-- with NO PAD, as utf8mb4_0900_bin does on MySQL. utf8mb4_0900_bin itself exists only from
-- MariaDB 11.4.5.
CREATE TABLE IF NOT EXISTS clew_task (
  task_id             VARCHAR(64)   NOT NULL PRIMARY KEY,
  execution_id        VARCHAR(64)   NOT NULL,
  tool_name           VARCHAR(255)  NOT NULL,
  owner               VARCHAR(1024),
  owner_hash          CHAR(64),
  attributes          LONGTEXT NOT NULL,
  on_takeover         VARCHAR(16)   NOT NULL,
  created_at          BIGINT        NOT NULL,
  ttl_ms              BIGINT        NOT NULL,
  expires_at          BIGINT        NOT NULL,
  state               VARCHAR(16)   NOT NULL,
  status_message      LONGTEXT,
  last_updated_at     BIGINT        NOT NULL,
  lease_owner         VARCHAR(255),
  lease_expires_at    BIGINT,
  lease_token         VARCHAR(32),
  attempts            INT           NOT NULL,
  pending_key         VARCHAR(1024),
  pending_request     LONGTEXT,
  input_responses     LONGTEXT,
  arguments           LONGTEXT,
  client_capabilities LONGTEXT,
  outcome             LONGTEXT,
  journal             LONGTEXT NOT NULL,
  INDEX clew_task_expires_at (expires_at),
  INDEX clew_task_active (state, expires_at),
  INDEX clew_task_owner (owner_hash, state, expires_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin;
