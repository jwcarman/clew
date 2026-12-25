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

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The store's SQL, one statement per operation, for one table. Every statement is a fixed text with
 * the table name put in, which must be a plain or schema-qualified identifier; every value is a
 * bind parameter. The column names are those of {@link JdbcTaskColumns}, and the order of the
 * insert's columns is the order of {@link JdbcTaskColumns#values}.
 *
 * <p>Each write is one {@code UPDATE ... WHERE task_id = ? AND <guard>}: the database checks the
 * guard and applies the effect as one atomic step, and the update count says whether it did. A
 * running task's writes are fenced by the lease it holds: its owner, deadline and token.
 */
final class JdbcTaskStatements {

  /** A plain identifier, optionally qualified by a schema: safe to put into SQL as it is. */
  private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z_]\\w*(\\.[A-Za-z_]\\w*)?");

  final String insert;
  final String select;
  final String claim;
  final String renewLease;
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
  final String abandoned;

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
    insert =
        """
        INSERT INTO %s (task_id, execution_id, tool_name, owner, owner_hash, attributes,
          on_takeover, created_at, ttl_ms, expires_at, state, status_message, last_updated_at,
          lease_owner, lease_expires_at, lease_token, attempts, pending_key, pending_request,
          input_responses, arguments, client_capabilities, outcome, journal)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """
            .formatted(tableName);
    select =
        """
        SELECT
          task_id, execution_id, tool_name, owner, owner_hash, attributes, on_takeover,
          created_at, ttl_ms, expires_at, state, status_message, last_updated_at,
          lease_owner, lease_expires_at, lease_token, attempts, pending_key, pending_request,
          input_responses, arguments, client_capabilities, outcome, journal
        FROM %s
        WHERE task_id = ?
        """
            .formatted(tableName);
    // The attempts are set first: MySQL and MariaDB assign left to right, each assignment seeing
    // the ones before it, so the old lease must still be in place when it is counted. The claim
    // takes the lease and now, and matches a working, live task with no lease or an expired one.
    claim =
        """
        UPDATE %s SET
          attempts = attempts + CASE WHEN lease_expires_at IS NULL THEN 0 ELSE 1 END,
          lease_owner = ?, lease_expires_at = ?, lease_token = ?,
          last_updated_at = ?
        WHERE task_id = ?
          AND state = 'WORKING'
          AND expires_at > ?
          AND (lease_expires_at IS NULL OR lease_expires_at <= ?)
        """
            .formatted(tableName);
    renewLease =
        """
        UPDATE %s SET
          lease_owner = ?, lease_expires_at = ?, lease_token = ?
        WHERE task_id = ?
          AND state = 'WORKING' AND lease_owner = ? AND lease_expires_at = ? AND lease_token = ?
        """
            .formatted(tableName);
    recordJournal =
        """
        UPDATE %s SET
          journal = ?
        WHERE task_id = ?
          AND state = 'WORKING' AND lease_owner = ? AND lease_expires_at = ? AND lease_token = ?
        """
            .formatted(tableName);
    reportStatus =
        """
        UPDATE %s SET
          status_message = ?, last_updated_at = ?
        WHERE task_id = ?
          AND state = 'WORKING' AND lease_owner = ? AND lease_expires_at = ? AND lease_token = ?
        """
            .formatted(tableName);
    complete =
        """
        UPDATE %s SET
          state = 'COMPLETED', last_updated_at = ?,
          lease_owner = NULL, lease_expires_at = NULL, lease_token = NULL,
          outcome = ?,
          pending_key = NULL, pending_request = NULL, input_responses = NULL
        WHERE task_id = ?
          AND state = 'WORKING' AND lease_owner = ? AND lease_expires_at = ? AND lease_token = ?
        """
            .formatted(tableName);
    fail =
        """
        UPDATE %s SET
          state = 'FAILED', last_updated_at = ?,
          lease_owner = NULL, lease_expires_at = NULL, lease_token = NULL,
          outcome = ?, status_message = ?,
          pending_key = NULL, pending_request = NULL, input_responses = NULL
        WHERE task_id = ?
          AND state = 'WORKING' AND lease_owner = ? AND lease_expires_at = ? AND lease_token = ?
        """
            .formatted(tableName);
    awaitInput =
        """
        UPDATE %s SET
          state = 'INPUT_REQUIRED', last_updated_at = ?,
          lease_owner = NULL, lease_expires_at = NULL, lease_token = NULL,
          journal = ?, pending_key = ?, pending_request = ?, input_responses = NULL
        WHERE task_id = ?
          AND state = 'WORKING' AND lease_owner = ? AND lease_expires_at = ? AND lease_token = ?
        """
            .formatted(tableName);
    pendingKey =
        """
        SELECT pending_key FROM %s
        WHERE task_id = ? AND state = 'INPUT_REQUIRED' AND expires_at > ?
        """
            .formatted(tableName);
    resumeNamed =
        """
        UPDATE %s SET
          state = 'WORKING', last_updated_at = ?, input_responses = ?,
          lease_owner = ?, lease_expires_at = ?, lease_token = ?
        WHERE task_id = ?
          AND state = 'INPUT_REQUIRED' AND pending_key = ? AND expires_at > ? AND owner = ?
        """
            .formatted(tableName);
    resumeAnonymous =
        """
        UPDATE %s SET
          state = 'WORKING', last_updated_at = ?, input_responses = ?,
          lease_owner = ?, lease_expires_at = ?, lease_token = ?
        WHERE task_id = ?
          AND state = 'INPUT_REQUIRED' AND pending_key = ? AND expires_at > ? AND owner IS NULL
        """
            .formatted(tableName);
    cancelNamed =
        """
        UPDATE %s SET
          state = 'CANCELLED', last_updated_at = ?,
          lease_owner = NULL, lease_expires_at = NULL, lease_token = NULL,
          pending_key = NULL, pending_request = NULL, input_responses = NULL
        WHERE task_id = ?
          AND state IN ('WORKING', 'INPUT_REQUIRED') AND expires_at > ? AND owner = ?
        """
            .formatted(tableName);
    cancelAnonymous =
        """
        UPDATE %s SET
          state = 'CANCELLED', last_updated_at = ?,
          lease_owner = NULL, lease_expires_at = NULL, lease_token = NULL,
          pending_key = NULL, pending_request = NULL, input_responses = NULL
        WHERE task_id = ?
          AND state IN ('WORKING', 'INPUT_REQUIRED') AND expires_at > ? AND owner IS NULL
        """
            .formatted(tableName);
    deleteExpired =
        """
        DELETE FROM %s WHERE expires_at <= ?
        """
            .formatted(tableName);
    // The total reads only the index on (state, expires_at). The owner's count looks the owner's
    // rows up by the index on (owner_hash, state, expires_at), then compares the owner exactly.
    countActive =
        """
        SELECT COUNT(*) FROM %s
        WHERE state IN ('WORKING', 'INPUT_REQUIRED') AND expires_at > ?
        """
            .formatted(tableName);
    countOwnerNamed =
        """
        SELECT COUNT(*) FROM %s
        WHERE owner_hash = ? AND owner = ?
          AND state IN ('WORKING', 'INPUT_REQUIRED') AND expires_at > ?
        """
            .formatted(tableName);
    countOwnerAnonymous =
        """
        SELECT COUNT(*) FROM %s
        WHERE owner_hash IS NULL AND owner IS NULL
          AND state IN ('WORKING', 'INPUT_REQUIRED') AND expires_at > ?
        """
            .formatted(tableName);
    // The guard of the claim. The index on (state, expires_at) finds the live working tasks, in
    // this order; the lease of each is then checked, up to the limit of abandoned ones.
    abandoned =
        """
        SELECT task_id FROM %s
        WHERE state = 'WORKING' AND expires_at > ?
          AND (lease_expires_at IS NULL OR lease_expires_at <= ?)
        ORDER BY expires_at
        LIMIT ?
        """
            .formatted(tableName);
  }
}
