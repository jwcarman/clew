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
package org.jwcarman.clew.engine.replay;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import tools.jackson.databind.JsonNode;

/**
 * The client's {@code inputResponses}: its answers to earlier input requests, keyed by the request
 * key.
 *
 * <p>This is clew's wire: the envelope is checked here, and an accepted {@code content} is read
 * into the user's type later by its {@link ElicitationShape}. Every rejection is -32602.
 */
final class InputResponses {

  private static final String FIELD = "inputResponses";
  private static final String ACTION = "action";
  private static final String CONTENT = "content";
  private static final String ACCEPT = "accept";
  private static final Set<String> ACTIONS = Set.of(ACCEPT, "decline", "cancel");
  private static final InputResponses NONE = new InputResponses(null);

  private final JsonNode responses;

  private InputResponses(JsonNode responses) {
    this.responses = responses;
  }

  /**
   * The {@code inputResponses} of a request's {@code params}; {@link #none()} when absent.
   *
   * @throws InvalidParams {@code inputResponses must be an object} if present but not an object,
   *     null included
   */
  static InputResponses parse(JsonNode params) {
    JsonNode node = params == null ? null : params.get(FIELD);
    if (node == null) {
      return NONE;
    }
    if (!node.isObject()) {
      throw new InvalidParams(FIELD + " must be an object");
    }
    return new InputResponses(node);
  }

  /**
   * The responses in an {@code inputResponses} object the caller has checked; {@link #none()} when
   * null.
   */
  static InputResponses of(JsonNode responses) {
    return responses == null ? NONE : new InputResponses(responses);
  }

  /** No responses. */
  static InputResponses none() {
    return NONE;
  }

  /** The raw response for {@code key}, if the client sent one; a JSON null counts as sent. */
  Optional<JsonNode> get(String key) {
    return responses == null ? Optional.empty() : Optional.ofNullable(responses.get(key));
  }

  /**
   * The well-formed answer in {@code response}: an object whose {@code action} is {@code accept},
   * {@code decline} or {@code cancel}, with an object {@code content} when accepted. Content sent
   * with a decline or a cancel is dropped.
   *
   * @throws InvalidParams {@code Invalid input response '<key>'}, the key made log-safe, if the
   *     response is missing, null or not an object, has another action, or accepts without an
   *     object {@code content}
   */
  static Answer answer(String key, JsonNode response) {
    if (response == null || !response.isObject()) {
      throw invalid(key);
    }
    JsonNode action = response.get(ACTION);
    if (action == null || !action.isString() || !ACTIONS.contains(action.stringValue())) {
      throw invalid(key);
    }
    if (!ACCEPT.equals(action.stringValue())) {
      return new Answer(action.stringValue(), null);
    }
    JsonNode content = response.get(CONTENT);
    if (content == null || !content.isObject()) {
      throw invalid(key);
    }
    return new Answer(ACCEPT, content);
  }

  /** The -32602 {@code Invalid input response '<key>'}, the key made log-safe. */
  static InvalidParams invalid(String key) {
    return new InvalidParams("Invalid input response '" + LogSafe.clientString(key) + "'");
  }

  /**
   * A client's answer to one input request.
   *
   * @param action {@code accept}, {@code decline} or {@code cancel}
   * @param content the accepted object; null unless {@code action} is {@code accept}
   */
  record Answer(String action, JsonNode content) {

    /** Checks that the action is present. */
    Answer {
      Objects.requireNonNull(action, "action");
    }
  }
}
