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
package org.jwcarman.clew.engine.task;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.jwcarman.clew.api.TakeoverPolicy;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.FloatNode;
import tools.jackson.databind.node.ObjectNode;

/** Encodes a {@link TaskRecord} as versioned JSON text and decodes it, for durable task stores. */
public final class TaskRecordCodec {

  private static final int VERSION = 1;

  private static final String TASK_ID = "taskId";
  private static final String REQUEST = "request";
  private static final String PHASE = "phase";
  private static final String INPUT = "input";
  private static final String CLIENT_CAPABILITIES = "clientCapabilities";
  private static final String LEASE = "lease";
  private static final String STATUS_MESSAGE = "statusMessage";
  private static final String OUTCOME = "outcome";
  private static final String PENDING_REQUEST = "pendingRequest";
  private static final String INPUT_RESPONSES = "inputResponses";

  /**
   * Neither the application mapper nor the HTTP wire mapper: it reads floats as {@code BigDecimal}
   * and keeps their trailing zeros, so a number comes back with the digits it was written with.
   */
  private static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private TaskRecordCodec() {}

  /**
   * Encodes a task as JSON text carrying the format version. Decoding that text and encoding it
   * again gives the same text; the decoded record need not equal the original, because a number
   * node may read back as a different node kind.
   *
   * @param task the task
   * @return the text
   */
  public static String encode(TaskRecord task) {
    Objects.requireNonNull(task, "task");
    ObjectNode root = MAPPER.createObjectNode();
    root.put("v", VERSION);
    root.put(TASK_ID, task.taskId());
    root.put("executionId", task.executionId());
    root.set(REQUEST, requestNode(task.request()));
    root.set(PHASE, phaseNode(task.phase()));
    root.set("journal", exact(task.journal()));
    if (task.input() != null) {
      root.set(INPUT, inputNode(task.input()));
    }
    if (task.lease() != null) {
      ObjectNode lease = root.putObject(LEASE);
      lease.put("owner", task.lease().owner());
      lease.put("expiresAt", task.lease().expiresAt().toString());
    }
    return MAPPER.writeValueAsString(root);
  }

  /**
   * Decodes text that {@link #encode} wrote.
   *
   * @param text the text
   * @return the task
   * @throws IllegalArgumentException if the text is not valid, is missing a required field, or has
   *     a format version this codec does not know
   */
  public static TaskRecord decode(String text) {
    Objects.requireNonNull(text, "text");
    try {
      JsonNode root = MAPPER.readTree(text);
      if (!root.isObject()) {
        throw new IllegalArgumentException("A task record is a JSON object");
      }
      JsonNode version = root.get("v");
      if (version == null || !version.isInt() || version.intValue() != VERSION) {
        throw new IllegalArgumentException("Unsupported task record version " + version);
      }
      return new TaskRecord(
          text(root, TASK_ID),
          text(root, "executionId"),
          requestOf(object(root, REQUEST)),
          phaseOf(object(root, PHASE)),
          array(root, "journal"),
          inputOf(root.get(INPUT)),
          leaseOf(root.get(LEASE)));
    } catch (IllegalArgumentException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Cannot decode the task record: " + e.getMessage(), e);
    }
  }

  private static ObjectNode requestNode(TaskRequest request) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("toolName", request.toolName());
    setIfPresent(node, "arguments", request.arguments());
    setIfPresent(node, CLIENT_CAPABILITIES, request.clientCapabilities());
    if (request.principal() != null) {
      node.put("principal", request.principal());
    }
    node.put("onTakeover", request.onTakeover().name());
    node.put("createdAt", request.createdAt().toString());
    node.put("ttl", request.ttl().toString());
    return node;
  }

  private static ObjectNode phaseNode(TaskPhase phase) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("state", phase.state().name());
    if (phase.statusMessage() != null) {
      node.put(STATUS_MESSAGE, phase.statusMessage());
    }
    node.put("lastUpdatedAt", phase.lastUpdatedAt().toString());
    setIfPresent(node, OUTCOME, phase.outcome());
    return node;
  }

  private static ObjectNode inputNode(TaskInput input) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("pendingKey", input.pendingKey());
    node.set(PENDING_REQUEST, exact(input.pendingRequest()));
    setIfPresent(node, INPUT_RESPONSES, input.inputResponses());
    return node;
  }

  /**
   * A copy of {@code tree} with every float node as a {@code BigDecimal} node, so the first write
   * already has the form every later round gives it. The caller's tree is shared and never changed.
   */
  private static JsonNode exact(JsonNode tree) {
    if (tree instanceof ObjectNode object) {
      ObjectNode copy = MAPPER.createObjectNode();
      object.properties().forEach(entry -> copy.set(entry.getKey(), exact(entry.getValue())));
      return copy;
    }
    if (tree instanceof ArrayNode array) {
      ArrayNode copy = MAPPER.createArrayNode();
      array.forEach(element -> copy.add(exact(element)));
      return copy;
    }
    if (tree instanceof DoubleNode number && Double.isFinite(number.doubleValue())) {
      return DecimalNode.valueOf(BigDecimal.valueOf(number.doubleValue()));
    }
    if (tree instanceof FloatNode number && Float.isFinite(number.floatValue())) {
      return DecimalNode.valueOf(new BigDecimal(Float.toString(number.floatValue())));
    }
    return tree;
  }

  private static void setIfPresent(ObjectNode node, String field, JsonNode value) {
    if (value != null) {
      node.set(field, exact(value));
    }
  }

  private static TaskRequest requestOf(ObjectNode node) {
    JsonNode capabilities = node.get(CLIENT_CAPABILITIES);
    return new TaskRequest(
        text(node, "toolName"),
        node.get("arguments"),
        capabilities == null ? null : objectValue(capabilities, CLIENT_CAPABILITIES),
        optionalText(node, "principal"),
        TakeoverPolicy.valueOf(text(node, "onTakeover")),
        Instant.parse(text(node, "createdAt")),
        Duration.parse(text(node, "ttl")));
  }

  private static TaskPhase phaseOf(ObjectNode node) {
    return new TaskPhase(
        TaskState.valueOf(text(node, "state")),
        optionalText(node, STATUS_MESSAGE),
        Instant.parse(text(node, "lastUpdatedAt")),
        node.get(OUTCOME));
  }

  private static TaskInput inputOf(JsonNode node) {
    if (node == null) {
      return null;
    }
    ObjectNode input = objectValue(node, INPUT);
    return new TaskInput(
        text(input, "pendingKey"), required(input, PENDING_REQUEST), input.get(INPUT_RESPONSES));
  }

  private static Lease leaseOf(JsonNode node) {
    if (node == null) {
      return null;
    }
    ObjectNode lease = objectValue(node, LEASE);
    return new Lease(text(lease, "owner"), Instant.parse(text(lease, "expiresAt")));
  }

  private static JsonNode required(JsonNode parent, String field) {
    JsonNode value = parent.get(field);
    if (value == null) {
      throw new IllegalArgumentException("The task record has no '" + field + "'");
    }
    return value;
  }

  private static String text(JsonNode parent, String field) {
    JsonNode value = required(parent, field);
    if (!value.isString()) {
      throw new IllegalArgumentException("The task record's '" + field + "' is not a string");
    }
    return value.stringValue();
  }

  private static String optionalText(JsonNode parent, String field) {
    return parent.has(field) ? text(parent, field) : null;
  }

  private static ObjectNode object(JsonNode parent, String field) {
    return objectValue(required(parent, field), field);
  }

  private static ObjectNode objectValue(JsonNode value, String field) {
    if (value instanceof ObjectNode object) {
      return object;
    }
    throw new IllegalArgumentException("The task record's '" + field + "' is not an object");
  }

  private static ArrayNode array(JsonNode parent, String field) {
    if (required(parent, field) instanceof ArrayNode array) {
      return array;
    }
    throw new IllegalArgumentException("The task record's '" + field + "' is not an array");
  }
}
