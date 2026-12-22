-- clew's event tables for H2, which clew-event-jdbc's JdbcEventStore reads and writes.
-- clew never runs this script: apply it with Flyway, Liquibase, spring.sql.init or by hand
-- before the application starts. It creates only what is missing, so it can run on every
-- startup (spring.sql.init.mode=always).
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
CREATE TABLE IF NOT EXISTS clew_event_counter (
  name             VARCHAR(255) NOT NULL PRIMARY KEY,
  position         BIGINT       DEFAULT 0 NOT NULL,
  last_appended_at BIGINT       DEFAULT 0 NOT NULL
);
CREATE TABLE IF NOT EXISTS clew_event (
  name        VARCHAR(255) NOT NULL,
  position    BIGINT       NOT NULL,
  event_id    VARCHAR(255) NOT NULL,
  occurred_at BIGINT       NOT NULL,
  appended_at BIGINT       NOT NULL,
  data        CLOB NOT NULL,
  PRIMARY KEY (name, position)
);
CREATE INDEX IF NOT EXISTS clew_event_appended_at ON clew_event (name, appended_at);
