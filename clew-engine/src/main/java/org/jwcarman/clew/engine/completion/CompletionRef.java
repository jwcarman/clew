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
package org.jwcarman.clew.engine.completion;

import java.util.Objects;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;

/**
 * What a completion is for: a prompt by name ({@code ref/prompt}, spec {@code PromptReference}) or
 * a resource template by its URI template as written ({@code ref/resource}, spec {@code
 * ResourceTemplateReference}).
 *
 * @param type the spec reference type, {@link #PROMPT_TYPE} or {@link #RESOURCE_TYPE}
 * @param name the prompt name, or the URI template
 */
public record CompletionRef(String type, String name) {

  /** The spec type of a prompt reference. */
  public static final String PROMPT_TYPE = "ref/prompt";

  /** The spec type of a resource template reference. */
  public static final String RESOURCE_TYPE = "ref/resource";

  /** Requires the type, one of {@link #PROMPT_TYPE} and {@link #RESOURCE_TYPE}, and the name. */
  public CompletionRef {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(name, "name");
    if (!type.equals(PROMPT_TYPE) && !type.equals(RESOURCE_TYPE)) {
      throw new IllegalArgumentException("Unknown reference type: " + type);
    }
  }

  /** Returns a reference to the prompt named {@code name}. */
  public static CompletionRef prompt(String name) {
    return new CompletionRef(PROMPT_TYPE, name);
  }

  /** Returns a reference to the resource template written as {@code uriTemplate}. */
  public static CompletionRef resourceTemplate(String uriTemplate) {
    return new CompletionRef(RESOURCE_TYPE, uriTemplate);
  }

  /**
   * Reads the {@code ref} of a {@code completion/complete} request.
   *
   * @throws JsonRpcException.InvalidParams if {@code ref} is not an object, its {@code type} is not
   *     a string naming a known reference type, or it lacks the string {@code name} (a prompt) or
   *     {@code uri} (a resource template) that type requires
   */
  public static CompletionRef parse(JsonNode ref) {
    if (ref == null || !ref.isObject()) {
      throw new JsonRpcException.InvalidParams("completion/complete requires a ref object");
    }
    JsonNode type = ref.get("type");
    if (type == null || !type.isString()) {
      throw new JsonRpcException.InvalidParams("completion/complete ref requires a type");
    }
    return switch (type.asString()) {
      case PROMPT_TYPE -> prompt(requiredString(ref, "name"));
      case RESOURCE_TYPE -> resourceTemplate(requiredString(ref, "uri"));
      default ->
          throw new JsonRpcException.InvalidParams(
              "Unknown reference type: " + LogSafe.clientString(type.asString()));
    };
  }

  /** Returns whether this refers to a prompt rather than a resource template. */
  public boolean isPrompt() {
    return type.equals(PROMPT_TYPE);
  }

  /**
   * Names what this refers to in a message, as {@code prompt 'greeting'} or {@code resource
   * template 'files://{+path}'}.
   */
  public String describe() {
    return "%s '%s'".formatted(isPrompt() ? "prompt" : "resource template", name);
  }

  private static String requiredString(JsonNode ref, String field) {
    JsonNode value = ref.get(field);
    if (value == null || !value.isString()) {
      throw new JsonRpcException.InvalidParams(
          "completion/complete ref of type %s requires a string %s"
              .formatted(ref.get("type").asString(), field));
    }
    return value.asString();
  }
}
