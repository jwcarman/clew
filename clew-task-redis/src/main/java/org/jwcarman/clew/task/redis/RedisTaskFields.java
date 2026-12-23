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
package org.jwcarman.clew.task.redis;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskInput;
import org.jwcarman.clew.engine.task.TaskJson;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * How the Redis store lays a task out: a flat map of named text fields, one per part, so that each
 * operation can write only the parts it changes.
 *
 * <p>Instants are epoch milliseconds, which is lossless because the records hold milliseconds. The
 * ttl is milliseconds. Enums use their Java names. The JSON trees are {@link TaskJson} text. Parts
 * that are null have no field.
 */
final class RedisTaskFields {

  /** The task's ID. */
  static final String TASK_ID = "task_id";

  /** The ID of the task's current execution. */
  static final String EXECUTION_ID = "execution_id";

  /** The name of the tool the task runs. */
  static final String TOOL_NAME = "tool_name";

  /** Who the task belongs to, its opaque owner key; absent when anonymous. */
  static final String OWNER = "owner";

  /** The task's free-form attributes, as JSON object text. */
  static final String ATTRIBUTES = "attributes";

  /** The takeover policy's name. */
  static final String ON_TAKEOVER = "on_takeover";

  /** When the task was created, in epoch milliseconds. */
  static final String CREATED_AT = "created_at";

  /** The task's time to live, in milliseconds. */
  static final String TTL_MS = "ttl_ms";

  /** The task's state's name. */
  static final String STATE = "state";

  /** The task's status message; absent when there is none. */
  static final String STATUS_MESSAGE = "status_message";

  /** When the phase last changed, in epoch milliseconds. */
  static final String LAST_UPDATED_AT = "last_updated_at";

  /** The node that holds the lease; absent when there is no lease. */
  static final String LEASE_OWNER = "lease_owner";

  /** When the lease ends, in epoch milliseconds; absent when there is no lease. */
  static final String LEASE_EXPIRES_AT = "lease_expires_at";

  /** The lease's token, which tells one claim's leases from another's; absent with no lease. */
  static final String LEASE_TOKEN = "lease_token";

  /** How many times the task has been started, in decimal. */
  static final String ATTEMPTS = "attempts";

  /** The key of the input the task waits on; absent when there is none. */
  static final String PENDING_KEY = "pending_key";

  /** The tool arguments, as JSON text. */
  static final String ARGUMENTS = "arguments";

  /** The client's capabilities, as JSON text. */
  static final String CLIENT_CAPABILITIES = "client_capabilities";

  /** The result or error of a settled task, as JSON text. */
  static final String OUTCOME = "outcome";

  /** The input request the task waits on, as JSON text. */
  static final String PENDING_REQUEST = "pending_request";

  /** The responses the client gave to the input request, as JSON text. */
  static final String INPUT_RESPONSES = "input_responses";

  /** The journal of the task's replayable steps, as JSON array text. */
  static final String JOURNAL = "journal";

  /** Every field name a record can have. */
  static final List<String> NAMES =
      List.of(
          TASK_ID,
          EXECUTION_ID,
          TOOL_NAME,
          OWNER,
          ATTRIBUTES,
          ON_TAKEOVER,
          CREATED_AT,
          TTL_MS,
          STATE,
          STATUS_MESSAGE,
          LAST_UPDATED_AT,
          LEASE_OWNER,
          LEASE_EXPIRES_AT,
          LEASE_TOKEN,
          ATTEMPTS,
          PENDING_KEY,
          ARGUMENTS,
          CLIENT_CAPABILITIES,
          OUTCOME,
          PENDING_REQUEST,
          INPUT_RESPONSES,
          JOURNAL);

  private RedisTaskFields() {}

  /**
   * Returns the task's fields; a part that is null has no entry. Mapping the result back and
   * calling this again gives the same fields, though the rebuilt record need not equal the
   * original, because a number node may read back as a different node kind.
   *
   * @param task the task
   * @return the fields, by name
   */
  static Map<String, String> toFields(TaskRecord task) {
    Objects.requireNonNull(task, "task");
    TaskRequest request = task.request();
    TaskPhase phase = task.phase();
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put(TASK_ID, task.taskId());
    fields.put(EXECUTION_ID, task.executionId());
    fields.put(TOOL_NAME, request.toolName());
    putIfPresent(fields, OWNER, request.owner());
    fields.put(ATTRIBUTES, text(request.attributes()));
    fields.put(ON_TAKEOVER, request.onTakeover().name());
    fields.put(CREATED_AT, millis(request.createdAt()));
    fields.put(TTL_MS, Long.toString(request.ttl().toMillis()));
    fields.put(STATE, phase.state().name());
    putIfPresent(fields, STATUS_MESSAGE, phase.statusMessage());
    fields.put(LAST_UPDATED_AT, millis(phase.lastUpdatedAt()));
    if (task.lease() != null) {
      fields.put(LEASE_OWNER, task.lease().owner());
      fields.put(LEASE_EXPIRES_AT, millis(task.lease().expiresAt()));
      fields.put(LEASE_TOKEN, task.lease().token());
    }
    fields.put(ATTEMPTS, Integer.toString(task.attempts()));
    if (task.input() != null) {
      fields.put(PENDING_KEY, task.input().pendingKey());
      fields.put(PENDING_REQUEST, text(task.input().pendingRequest()));
      putTree(fields, INPUT_RESPONSES, task.input().inputResponses());
    }
    putTree(fields, ARGUMENTS, request.arguments());
    putTree(fields, CLIENT_CAPABILITIES, request.clientCapabilities());
    putTree(fields, OUTCOME, phase.outcome());
    fields.put(JOURNAL, text(task.journal()));
    return fields;
  }

  /**
   * Rebuilds a task from the fields {@link #toFields} wrote. Fields it does not know, such as a
   * store's version, are ignored.
   *
   * @param fields the fields, by name
   * @return the task
   * @throws IllegalArgumentException if a required field is missing or a field's text is not valid
   */
  static TaskRecord fromFields(Map<String, String> fields) {
    Objects.requireNonNull(fields, "fields");
    try {
      String capabilities = fields.get(CLIENT_CAPABILITIES);
      TaskRequest request =
          TaskRequest.builder()
              .toolName(required(fields, TOOL_NAME))
              .arguments(tree(fields.get(ARGUMENTS)))
              .clientCapabilities(
                  capabilities == null ? null : object(CLIENT_CAPABILITIES, capabilities))
              .owner(fields.get(OWNER))
              .attributes(object(ATTRIBUTES, required(fields, ATTRIBUTES)))
              .onTakeover(TakeoverPolicy.valueOf(required(fields, ON_TAKEOVER)))
              .createdAt(instant(fields, CREATED_AT))
              .ttl(Duration.ofMillis(number(fields, TTL_MS)))
              .build();
      TaskPhase phase =
          TaskPhase.builder()
              .state(TaskState.valueOf(required(fields, STATE)))
              .statusMessage(fields.get(STATUS_MESSAGE))
              .lastUpdatedAt(instant(fields, LAST_UPDATED_AT))
              .outcome(tree(fields.get(OUTCOME)))
              .build();
      return TaskRecord.builder()
          .taskId(required(fields, TASK_ID))
          .executionId(required(fields, EXECUTION_ID))
          .request(request)
          .phase(phase)
          .journal(array(required(fields, JOURNAL)))
          .input(inputOf(fields))
          .lease(leaseOf(fields))
          .attempts(Math.toIntExact(number(fields, ATTEMPTS)))
          .build();
    } catch (ArithmeticException e) {
      // Attempts beyond an int; the field readers throw IllegalArgumentException themselves.
      throw new IllegalArgumentException(
          "Cannot rebuild the task from its fields: " + e.getMessage(), e);
    }
  }

  private static TaskInput inputOf(Map<String, String> fields) {
    String key = fields.get(PENDING_KEY);
    if (key == null) {
      return null;
    }
    return TaskInput.builder()
        .pendingKey(key)
        .pendingRequest(tree(required(fields, PENDING_REQUEST)))
        .inputResponses(tree(fields.get(INPUT_RESPONSES)))
        .build();
  }

  private static Lease leaseOf(Map<String, String> fields) {
    String owner = fields.get(LEASE_OWNER);
    if (owner == null) {
      return null;
    }
    return new Lease(owner, instant(fields, LEASE_EXPIRES_AT), required(fields, LEASE_TOKEN));
  }

  private static void putIfPresent(Map<String, String> fields, String name, String value) {
    if (value != null) {
      fields.put(name, value);
    }
  }

  private static void putTree(Map<String, String> fields, String name, JsonNode value) {
    if (value != null) {
      fields.put(name, text(value));
    }
  }

  /** Returns a tree's field text. */
  static String text(JsonNode tree) {
    return TaskJson.write(tree);
  }

  /** Returns an instant's field text: its epoch milliseconds. */
  static String millis(Instant instant) {
    return Long.toString(instant.toEpochMilli());
  }

  private static JsonNode tree(String text) {
    return text == null ? null : TaskJson.read(text);
  }

  private static ObjectNode object(String name, String text) {
    if (TaskJson.read(text) instanceof ObjectNode object) {
      return object;
    }
    throw new IllegalArgumentException("The task's '" + name + "' is not an object");
  }

  private static ArrayNode array(String text) {
    if (TaskJson.read(text) instanceof ArrayNode array) {
      return array;
    }
    throw new IllegalArgumentException("The task's '" + JOURNAL + "' is not an array");
  }

  private static String required(Map<String, String> fields, String name) {
    String value = fields.get(name);
    if (value == null) {
      throw new IllegalArgumentException("The task has no '" + name + "' field");
    }
    return value;
  }

  private static long number(Map<String, String> fields, String name) {
    try {
      return Long.parseLong(required(fields, name));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("The task's '" + name + "' is not a number", e);
    }
  }

  private static Instant instant(Map<String, String> fields, String name) {
    return Instant.ofEpochMilli(number(fields, name));
  }
}
