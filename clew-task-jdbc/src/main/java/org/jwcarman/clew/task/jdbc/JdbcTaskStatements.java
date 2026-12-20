/*
 * Copyright © 2026 James Carman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jwcarman.clew.task.jdbc;

import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.ATTEMPTS;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.EXPIRES_AT;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.INPUT_RESPONSES;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.JOURNAL;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.LAST_UPDATED_AT;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.LEASE_EXPIRES_AT;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.LEASE_OWNER;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.NAMES;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.OUTCOME;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.OWNER;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.OWNER_HASH;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.PENDING_KEY;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.PENDING_REQUEST;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.STATE;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.STATUS_MESSAGE;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.TASK_ID;

import java.util.Collections;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jwcarman.clew.engine.task.TaskState;

/**
 * The store's SQL, one statement per operation, for one table. Every statement is built from the
 * fixed column names of {@link JdbcTaskColumns} and the table name, which must be a plain or
 * schema-qualified identifier; every value is a bind parameter.
 *
 * <p>Each write is one {@code UPDATE ... WHERE task_id = ? AND <guard>}: the database checks the
 * guard and applies the effect as one atomic step, and the update count says whether it did.
 */
final class JdbcTaskStatements {

  /** A plain identifier, optionally qualified by a schema: safe to put into SQL as it is. */
  private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z_]\\w*(\\.[A-Za-z_]\\w*)?");

  private static final String SET = " = ?";
  private static final String WHERE = " WHERE ";
  private static final String AND = " AND ";
  private static final String COMMA = ", ";
  private static final String TO_NULL = " = NULL";
  private static final String BY_ID = WHERE + TASK_ID + SET + AND;

  /** Clears the lease. */
  private static final String RELEASE = LEASE_OWNER + TO_NULL + COMMA + LEASE_EXPIRES_AT + TO_NULL;

  /** Clears the input. */
  private static final String FORGET =
      PENDING_KEY + TO_NULL + COMMA + PENDING_REQUEST + TO_NULL + COMMA + INPUT_RESPONSES + TO_NULL;

  /** Takes the held lease's owner and deadline: the fence of a running task's writes. */
  private static final String HELD =
      state(TaskState.WORKING) + AND + LEASE_OWNER + SET + AND + LEASE_EXPIRES_AT + SET;

  /** Takes now: the task has not expired. */
  private static final String LIVE = EXPIRES_AT + " > ?";

  /** Takes now twice: a working, live task with no lease or an expired one. */
  private static final String ABANDONED =
      state(TaskState.WORKING)
          + AND
          + LIVE
          + AND
          + "("
          + LEASE_EXPIRES_AT
          + " IS NULL OR "
          + LEASE_EXPIRES_AT
          + " <= ?)";

  /** Takes now twice: a working, live task whose lease has expired; its execution was lost. */
  private static final String LOST =
      state(TaskState.WORKING) + AND + LIVE + AND + LEASE_EXPIRES_AT + " <= ?";

  /** Takes the owner. */
  private static final String NAMED = OWNER + SET;

  /** Matches only a task with no owner. */
  private static final String ANONYMOUS = OWNER + " IS NULL";

  /** The states a task can still leave. */
  private static final String NOT_TERMINAL =
      STATE + " IN ('" + TaskState.WORKING.name() + "', '" + TaskState.INPUT_REQUIRED.name() + "')";

  final String insert;
  final String select;
  final String selectLive;
  final String claim;
  final String failAbandoned;
  final String renewLease;
  final String releaseLease;
  final String recordJournal;
  final String reportStatus;
  final String complete;
  final String fail;
  final String awaitInput;
  final String pendingKey;
  final String resumeNamed;
  final String resumeAnonymous;
  final String cancelNamed;
  final String cancelAnonymous;
  final String deleteExpired;
  final String countActive;
  final String countOwnerNamed;
  final String countOwnerAnonymous;
  final String probe;

  /**
   * Builds the statements for a table.
   *
   * @param tableName the table, as {@code name} or {@code schema.name}
   * @throws IllegalArgumentException if the table name is not a plain or schema-qualified
   *     identifier
   */
  JdbcTaskStatements(String tableName) {
    Objects.requireNonNull(tableName, "tableName");
    if (!TABLE_NAME.matcher(tableName).matches()) {
      throw new IllegalArgumentException(
          "The table name must be an identifier, optionally schema-qualified, but was '"
              + tableName
              + "'");
    }
    probe = "SELECT 1 FROM " + tableName + WHERE + "1 = 0";
    String update = "UPDATE " + tableName + " SET ";
    String columns = String.join(COMMA, NAMES);
    insert =
        "INSERT INTO "
            + tableName
            + " ("
            + columns
            + ") VALUES ("
            + String.join(COMMA, Collections.nCopies(NAMES.size(), "?"))
            + ")";
    select = "SELECT " + columns + " FROM " + tableName + WHERE + TASK_ID + SET;
    selectLive = select + AND + LIVE;
    // The attempts are set first: MySQL and MariaDB assign left to right, each assignment seeing
    // the ones before it, so the old lease must still be in place when it is counted.
    claim =
        update
            + ATTEMPTS
            + " = "
            + ATTEMPTS
            + " + CASE WHEN "
            + LEASE_EXPIRES_AT
            + " IS NULL THEN 0 ELSE 1 END"
            + COMMA
            + LEASE_OWNER
            + SET
            + COMMA
            + LEASE_EXPIRES_AT
            + SET
            + COMMA
            + LAST_UPDATED_AT
            + SET
            + BY_ID
            + ABANDONED;
    failAbandoned =
        update
            + ended(TaskState.FAILED)
            + COMMA
            + OUTCOME
            + SET
            + COMMA
            + STATUS_MESSAGE
            + SET
            + COMMA
            + FORGET
            + BY_ID
            + LOST;
    renewLease = update + LEASE_OWNER + SET + COMMA + LEASE_EXPIRES_AT + SET + BY_ID + HELD;
    releaseLease = update + LEASE_EXPIRES_AT + SET + BY_ID + HELD;
    recordJournal = update + JOURNAL + SET + BY_ID + HELD;
    reportStatus = update + STATUS_MESSAGE + SET + COMMA + LAST_UPDATED_AT + SET + BY_ID + HELD;
    complete =
        update + ended(TaskState.COMPLETED) + COMMA + OUTCOME + SET + COMMA + FORGET + BY_ID + HELD;
    fail =
        update
            + ended(TaskState.FAILED)
            + COMMA
            + OUTCOME
            + SET
            + COMMA
            + STATUS_MESSAGE
            + SET
            + COMMA
            + FORGET
            + BY_ID
            + HELD;
    awaitInput =
        update
            + phase(TaskState.INPUT_REQUIRED)
            + COMMA
            + RELEASE
            + COMMA
            + JOURNAL
            + SET
            + COMMA
            + PENDING_KEY
            + SET
            + COMMA
            + PENDING_REQUEST
            + SET
            + COMMA
            + INPUT_RESPONSES
            + TO_NULL
            + BY_ID
            + HELD;
    String resume =
        update
            + phase(TaskState.WORKING)
            + COMMA
            + INPUT_RESPONSES
            + SET
            + COMMA
            + LEASE_OWNER
            + SET
            + COMMA
            + LEASE_EXPIRES_AT
            + SET
            + BY_ID
            + state(TaskState.INPUT_REQUIRED)
            + AND
            + PENDING_KEY
            + SET
            + AND
            + LIVE
            + AND;
    pendingKey =
        "SELECT "
            + PENDING_KEY
            + " FROM "
            + tableName
            + BY_ID
            + state(TaskState.INPUT_REQUIRED)
            + AND
            + LIVE;
    resumeNamed = resume + NAMED;
    resumeAnonymous = resume + ANONYMOUS;
    String cancel =
        update
            + ended(TaskState.CANCELLED)
            + COMMA
            + FORGET
            + BY_ID
            + NOT_TERMINAL
            + AND
            + LIVE
            + AND;
    cancelNamed = cancel + NAMED;
    cancelAnonymous = cancel + ANONYMOUS;
    deleteExpired = "DELETE FROM " + tableName + WHERE + EXPIRES_AT + " <= ?";
    // The total reads only the index on (state, expires_at). The owner's count looks the owner's
    // rows up by the index on (owner_hash, state, expires_at), then compares the owner exactly.
    String active = WHERE + NOT_TERMINAL + AND + LIVE;
    String count = "SELECT COUNT(*) FROM " + tableName;
    countActive = count + active;
    countOwnerNamed =
        count + WHERE + OWNER_HASH + SET + AND + NAMED + AND + NOT_TERMINAL + AND + LIVE;
    countOwnerAnonymous =
        count + WHERE + OWNER_HASH + " IS NULL" + AND + ANONYMOUS + AND + NOT_TERMINAL + AND + LIVE;
  }

  /** Matches the given state. */
  private static String state(TaskState state) {
    return STATE + " = '" + state.name() + "'";
  }

  /** Takes now: sets the given state and stamps the phase. */
  private static String phase(TaskState state) {
    return state(state) + COMMA + LAST_UPDATED_AT + SET;
  }

  /** Takes now: sets the given end state, stamps the phase and releases the lease. */
  private static String ended(TaskState state) {
    return phase(state) + COMMA + RELEASE;
  }
}
