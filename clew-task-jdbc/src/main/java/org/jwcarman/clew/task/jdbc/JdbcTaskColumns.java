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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskInput;
import org.jwcarman.clew.engine.task.TaskJson;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import org.springframework.jdbc.core.SqlParameterValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * How the JDBC store lays a task out: one column per part, so that each operation can write only
 * the parts it changes.
 *
 * <p>Instants are {@code BIGINT} epoch milliseconds, which is lossless because the records hold
 * milliseconds; the ttl is milliseconds. Enums use their Java names. The JSON trees are {@link
 * TaskJson} text. A part that is null is a SQL {@code NULL}. {@code expires_at}, the creation time
 * plus the ttl, is not a part: it is written once, for the expiry index.
 */
final class JdbcTaskColumns {

  private static final String IS_NULL = "is null";

  /** The task's ID, the primary key. */
  static final String TASK_ID = "task_id";

  /** The ID of the task's current execution. */
  static final String EXECUTION_ID = "execution_id";

  /** The name of the tool the task runs. */
  static final String TOOL_NAME = "tool_name";

  /** Who the task belongs to, its opaque owner key; null when anonymous. */
  static final String OWNER = "owner";

  /**
   * The lowercase hex SHA-256 of the owner's UTF-8 bytes; null when anonymous. An owner is too long
   * for an index key on every database, so one owner's active tasks are looked up by this.
   */
  static final String OWNER_HASH = "owner_hash";

  /** The task's free-form attributes, as JSON object text. */
  static final String ATTRIBUTES = "attributes";

  /** The takeover policy's name. */
  static final String ON_TAKEOVER = "on_takeover";

  /** When the task was created, in epoch milliseconds. */
  static final String CREATED_AT = "created_at";

  /** The task's time to live, in milliseconds. */
  static final String TTL_MS = "ttl_ms";

  /** When the task expires, in epoch milliseconds: the creation time plus the ttl. */
  static final String EXPIRES_AT = "expires_at";

  /** The task's state's name. */
  static final String STATE = "state";

  /** The task's status message; null when there is none. */
  static final String STATUS_MESSAGE = "status_message";

  /** When the phase last changed, in epoch milliseconds. */
  static final String LAST_UPDATED_AT = "last_updated_at";

  /** The node that holds the lease; null when there is no lease. */
  static final String LEASE_OWNER = "lease_owner";

  /** When the lease ends, in epoch milliseconds; null when there is no lease. */
  static final String LEASE_EXPIRES_AT = "lease_expires_at";

  /** The lease's token, which tells one claim's leases from another's; null when there is none. */
  static final String LEASE_TOKEN = "lease_token";

  /** How many times the task has been started. */
  static final String ATTEMPTS = "attempts";

  /** The key of the input the task waits on; null when there is none. */
  static final String PENDING_KEY = "pending_key";

  /** The input request the task waits on, as JSON text. */
  static final String PENDING_REQUEST = "pending_request";

  /** The responses the client gave to the input request, as JSON text. */
  static final String INPUT_RESPONSES = "input_responses";

  /** The tool arguments, as JSON text. */
  static final String ARGUMENTS = "arguments";

  /** The client's capabilities, as JSON text. */
  static final String CLIENT_CAPABILITIES = "client_capabilities";

  /** The result or error of a settled task, as JSON text. */
  static final String OUTCOME = "outcome";

  /** The journal of the task's replayable steps, as JSON array text. */
  static final String JOURNAL = "journal";

  /** Every column, in the order {@link #values} gives their values. */
  static final List<String> NAMES =
      List.of(
          TASK_ID,
          EXECUTION_ID,
          TOOL_NAME,
          OWNER,
          OWNER_HASH,
          ATTRIBUTES,
          ON_TAKEOVER,
          CREATED_AT,
          TTL_MS,
          EXPIRES_AT,
          STATE,
          STATUS_MESSAGE,
          LAST_UPDATED_AT,
          LEASE_OWNER,
          LEASE_EXPIRES_AT,
          LEASE_TOKEN,
          ATTEMPTS,
          PENDING_KEY,
          PENDING_REQUEST,
          INPUT_RESPONSES,
          ARGUMENTS,
          CLIENT_CAPABILITIES,
          OUTCOME,
          JOURNAL);

  private JdbcTaskColumns() {}

  /**
   * Returns the value of every column for the task, in the order of {@link #NAMES}.
   *
   * @param task the task
   * @return the typed values
   */
  static Object[] values(TaskRecord task) {
    Objects.requireNonNull(task, "task");
    TaskRequest request = task.request();
    TaskPhase phase = task.phase();
    Lease lease = task.lease();
    TaskInput input = task.input();
    return new Object[] {
      text(task.taskId()),
      text(task.executionId()),
      text(request.toolName()),
      text(request.owner()),
      text(ownerHash(request.owner())),
      json(request.attributes()),
      text(request.onTakeover().name()),
      millis(request.createdAt()),
      number(request.ttl().toMillis()),
      millis(request.createdAt().plus(request.ttl())),
      text(phase.state().name()),
      text(phase.statusMessage()),
      millis(phase.lastUpdatedAt()),
      text(lease == null ? null : lease.owner()),
      millis(lease == null ? null : lease.expiresAt()),
      text(lease == null ? null : lease.token()),
      new SqlParameterValue(Types.INTEGER, task.attempts()),
      text(input == null ? null : input.pendingKey()),
      json(input == null ? null : input.pendingRequest()),
      json(input == null ? null : input.inputResponses()),
      json(request.arguments()),
      json(request.clientCapabilities()),
      json(phase.outcome()),
      json(task.journal())
    };
  }

  /**
   * Rebuilds the task in the current row of {@code row}.
   *
   * @param row a result set over every column of {@link #NAMES}
   * @return the task
   * @throws SQLException if a column cannot be read
   * @throws IllegalArgumentException if a required column is null or a value is not valid
   */
  static TaskRecord task(ResultSet row) throws SQLException {
    String capabilities = row.getString(CLIENT_CAPABILITIES);
    TaskRequest request =
        TaskRequest.builder()
            .toolName(required(row, TOOL_NAME))
            .arguments(tree(row.getString(ARGUMENTS)))
            .clientCapabilities(
                capabilities == null ? null : object(CLIENT_CAPABILITIES, capabilities))
            .owner(row.getString(OWNER))
            .attributes(object(ATTRIBUTES, required(row, ATTRIBUTES)))
            .onTakeover(TakeoverPolicy.valueOf(required(row, ON_TAKEOVER)))
            .createdAt(instant(row, CREATED_AT))
            .ttl(Duration.ofMillis(requiredNumber(row, TTL_MS)))
            .build();
    TaskPhase phase =
        TaskPhase.builder()
            .state(TaskState.valueOf(required(row, STATE)))
            .statusMessage(row.getString(STATUS_MESSAGE))
            .lastUpdatedAt(instant(row, LAST_UPDATED_AT))
            .outcome(tree(row.getString(OUTCOME)))
            .build();
    return TaskRecord.builder()
        .taskId(required(row, TASK_ID))
        .executionId(required(row, EXECUTION_ID))
        .request(request)
        .phase(phase)
        .journal(array(required(row, JOURNAL)))
        .input(inputOf(row))
        .lease(leaseOf(row))
        .attempts(requiredInt(row, ATTEMPTS))
        .build();
  }

  private static TaskInput inputOf(ResultSet row) throws SQLException {
    String key = row.getString(PENDING_KEY);
    if (key == null) {
      return null;
    }
    return TaskInput.builder()
        .pendingKey(key)
        .pendingRequest(tree(required(row, PENDING_REQUEST)))
        .inputResponses(tree(row.getString(INPUT_RESPONSES)))
        .build();
  }

  private static Lease leaseOf(ResultSet row) throws SQLException {
    String owner = row.getString(LEASE_OWNER);
    if (owner == null) {
      return null;
    }
    return new Lease(owner, instant(row, LEASE_EXPIRES_AT), required(row, LEASE_TOKEN));
  }

  /**
   * Returns the lowercase hex SHA-256 of the owner's UTF-8 bytes, as {@link #OWNER_HASH} holds it.
   *
   * @param owner the owner, or null for the anonymous owner
   * @return the owner's hash, or null for the anonymous owner
   */
  static String ownerHash(String owner) {
    if (owner == null) {
      return null;
    }
    try {
      MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(sha256.digest(owner.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform must provide SHA-256.
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  /** A string parameter, null included. */
  static SqlParameterValue text(String value) {
    return new SqlParameterValue(Types.VARCHAR, value);
  }

  /** A tree's {@link TaskJson} text as a parameter, null included. */
  static SqlParameterValue json(JsonNode tree) {
    return text(tree == null ? null : TaskJson.write(tree));
  }

  /** An instant's epoch milliseconds as a parameter, null included. */
  static SqlParameterValue millis(Instant instant) {
    return number(instant == null ? null : instant.toEpochMilli());
  }

  private static SqlParameterValue number(Long value) {
    return new SqlParameterValue(Types.BIGINT, value);
  }

  private static JsonNode tree(String text) {
    return text == null ? null : TaskJson.read(text);
  }

  private static ObjectNode object(String column, String text) {
    if (TaskJson.read(text) instanceof ObjectNode object) {
      return object;
    }
    throw invalid(column, "is not an object");
  }

  private static ArrayNode array(String text) {
    if (TaskJson.read(text) instanceof ArrayNode array) {
      return array;
    }
    throw invalid(JOURNAL, "is not an array");
  }

  private static String required(ResultSet row, String column) throws SQLException {
    String value = row.getString(column);
    if (value == null) {
      throw invalid(column, IS_NULL);
    }
    return value;
  }

  private static long requiredNumber(ResultSet row, String column) throws SQLException {
    Long value = row.getObject(column, Long.class);
    if (value == null) {
      throw invalid(column, IS_NULL);
    }
    return value;
  }

  private static int requiredInt(ResultSet row, String column) throws SQLException {
    Integer value = row.getObject(column, Integer.class);
    if (value == null) {
      throw invalid(column, IS_NULL);
    }
    return value;
  }

  private static IllegalArgumentException invalid(String column, String problem) {
    return new IllegalArgumentException("The task's '" + column + "' " + problem);
  }

  private static Instant instant(ResultSet row, String column) throws SQLException {
    return Instant.ofEpochMilli(requiredNumber(row, column));
  }
}
