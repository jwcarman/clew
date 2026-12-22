-- clew's event tables for MariaDB 10.6 or later, which clew-event-jdbc's JdbcEventStore reads and writes.
-- clew never runs this script: apply it with Flyway, Liquibase, spring.sql.init or by hand
-- before the application starts. It does nothing if the tables exist, so it can run on every
-- startup (spring.sql.init.mode=always), but it does not add an index to an existing table.
--
-- Another prefix than clew_: replace it throughout, index name included, and set
-- clew.events.jdbc.table-prefix to the same. Use letters, digits and underscore only.
--
-- clew_event_counter has one row per event name: the position of its newest event and that
-- event's append time. An append updates the row, and so locks it until its transaction ends.
-- Never delete a row or lower its position: clients would miss the events that then reuse
-- positions. After restoring a backup, raise every counter before the application starts, or
-- clients miss new events and are not told:
--   UPDATE clew_event_counter SET position = position + 1000000;
-- If you restore the same backup again, add more than the last time.
--
-- Times are epoch milliseconds, and data holds the event's JSON text, never a JSON type, so that
-- it comes back exactly. The index clew_event_appended_at serves the trim and reads by age.
-- An event whose own ID is longer than event_id fails its transaction.
--
-- The tables use utf8mb4_nopad_bin (MariaDB 10.2 or later), which compares byte for byte
-- with NO PAD, as utf8mb4_0900_bin does on MySQL. utf8mb4_0900_bin itself exists only from
-- MariaDB 11.4.5.
--
-- MariaDB 11.6.2 or later, at its default isolation level, refuses an append of a transaction that
-- began to read before another one published the same event. Run the application's transactions at
-- READ COMMITTED, or add ?sessionVariables=innodb_snapshot_isolation=OFF to the JDBC URL.
CREATE TABLE IF NOT EXISTS clew_event_counter (
  name             VARCHAR(255) NOT NULL PRIMARY KEY,
  position         BIGINT       NOT NULL,
  last_appended_at BIGINT       NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin;
CREATE TABLE IF NOT EXISTS clew_event (
  name        VARCHAR(255) NOT NULL,
  position    BIGINT       NOT NULL,
  event_id    VARCHAR(255) NOT NULL,
  occurred_at BIGINT       NOT NULL,
  appended_at BIGINT       NOT NULL,
  data        LONGTEXT NOT NULL,
  PRIMARY KEY (name, position),
  INDEX clew_event_appended_at (name, appended_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin;
