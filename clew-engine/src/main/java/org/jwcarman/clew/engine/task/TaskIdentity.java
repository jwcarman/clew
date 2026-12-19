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

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.jwcarman.clew.api.ClewIdentity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.LongNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * How a task carries its caller's {@link ClewIdentity}, so that the handler sees the same identity
 * on whichever node runs the task, after a resume or a takeover alike.
 *
 * <p>The task's {@linkplain TaskRequest#owner() owner} is the identity's {@link ClewIdentity#key()}
 * (null when anonymous), and its {@linkplain TaskRequest#attributes() attributes} hold the whole
 * identity under one key, written through clew's wire mapper:
 *
 * <pre>{@code
 * {"identity": {"issuer": "https://issuer.example", "subject": "alice", "claims": {"email": "a@x"}}}
 * }</pre>
 *
 * <p>{@code issuer} is null when the identity has none; {@code claims} is an object, written in key
 * order. Claims come back with one Java type per JSON kind on every store, as a JWT's claims are
 * read: {@code String}, {@code Boolean}, {@code Long} for an integral number ({@code BigInteger}
 * beyond its range), {@code Double} for a fraction, and {@code List<String>} for an array of
 * strings; any other shape is what the wire mapper reads it as. An anonymous task has no {@code
 * identity} attribute. Reading tolerates a missing {@code issuer} or {@code claims}, and drops
 * claims whose value is null.
 *
 * <p><strong>Internal</strong>: not part of clew's API; it may change in any minor version, without
 * notice.
 */
public final class TaskIdentity {

  /** The attribute that holds the identity. */
  public static final String ATTRIBUTE = "identity";

  private static final String ISSUER = "issuer";
  private static final String SUBJECT = "subject";
  private static final String CLAIMS = "claims";
  private static final String MALFORMED = "The task's identity attributes are malformed";
  private static final String MISMATCH = "The task's identity does not match its owner";

  private TaskIdentity() {}

  /**
   * Returns the attributes of a task created by {@code identity}: empty when anonymous, otherwise
   * the identity under {@link #ATTRIBUTE}.
   *
   * @param identity the caller
   * @param wire clew's wire mapper, which writes the claims
   * @return new attributes
   */
  public static ObjectNode attributes(ClewIdentity identity, ObjectMapper wire) {
    Objects.requireNonNull(identity, "identity");
    ObjectNode attributes = wire.createObjectNode();
    if (identity.isAnonymous()) {
      return attributes;
    }
    ObjectNode node = attributes.putObject(ATTRIBUTE);
    node.put(ISSUER, identity.issuer());
    node.put(SUBJECT, identity.subject());
    ObjectNode claims = node.putObject(CLAIMS);
    new TreeMap<>(identity.claims())
        .forEach((name, value) -> claims.set(name, canonical(wire.valueToTree(value))));
    return attributes;
  }

  /**
   * Rebuilds the identity of the caller that created a task, from its attributes, and checks it
   * against the task's owner.
   *
   * @param request the task's request
   * @param wire clew's wire mapper, which reads the claims
   * @return the identity; {@link ClewIdentity#ANONYMOUS} when the attributes hold none
   * @throws IllegalStateException if the identity attribute is not the shape {@link #attributes}
   *     writes, or if the rebuilt identity's key is not exactly the task's owner; either fails the
   *     task rather than run it as someone else
   */
  public static ClewIdentity of(TaskRequest request, ObjectMapper wire) {
    ClewIdentity identity = read(request.attributes(), wire);
    if (!Objects.equals(identity.key(), request.owner())) {
      throw new IllegalStateException(MISMATCH);
    }
    return identity;
  }

  private static ClewIdentity read(ObjectNode attributes, ObjectMapper wire) {
    if (!attributes.has(ATTRIBUTE)) {
      return ClewIdentity.ANONYMOUS;
    }
    JsonNode node = attributes.get(ATTRIBUTE);
    if (!node.isObject()) {
      throw new IllegalStateException(MALFORMED);
    }
    JsonNode subject = node.path(SUBJECT);
    JsonNode issuer = node.path(ISSUER);
    JsonNode claims = node.path(CLAIMS);
    if (!subject.isString()
        || !(issuer.isMissingNode() || issuer.isNull() || issuer.isString())
        || !(claims.isMissingNode() || claims.isObject())) {
      throw new IllegalStateException(MALFORMED);
    }
    Map<String, Object> values = new HashMap<>();
    claims
        .properties()
        .forEach(claim -> {
          if (!claim.getValue().isNull()) {
            values.put(claim.getKey(), claimValue(claim.getValue(), wire));
          }
        });
    return new ClewIdentity(
        issuer.isString() ? issuer.stringValue() : null, subject.stringValue(), values);
  }

  /** A claim's node with an integral number as a long and a fraction as a double. */
  private static JsonNode canonical(JsonNode value) {
    if (value.isIntegralNumber() && value.canConvertToLong()) {
      return LongNode.valueOf(value.longValue());
    }
    if (value.isNumber() && !value.isIntegralNumber()) {
      return DoubleNode.valueOf(value.doubleValue());
    }
    return value;
  }

  /**
   * A claim's Java value, one type per JSON kind whatever node the store gave back: a string is a
   * {@code String}, a boolean a {@code Boolean}, an integral number a {@code Long} (a {@code
   * BigInteger} beyond its range), a fraction a {@code Double}, and an array of strings a {@code
   * List<String>}; any other shape is what the wire mapper reads it as.
   */
  private static Object claimValue(JsonNode value, ObjectMapper wire) {
    if (value.isString()) {
      return value.stringValue();
    }
    if (value.isBoolean()) {
      return value.booleanValue();
    }
    if (value.isIntegralNumber()) {
      return value.canConvertToLong() ? (Object) value.longValue() : value.bigIntegerValue();
    }
    if (value.isNumber()) {
      return value.doubleValue();
    }
    if (value.isArray() && value.valueStream().allMatch(JsonNode::isString)) {
      return value.valueStream().map(JsonNode::stringValue).toList();
    }
    return wire.treeToValue(value, Object.class);
  }
}
