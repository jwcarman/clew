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

package org.jwcarman.clew.engine.tool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.BaseStream;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.api.ToolResult;
import org.jwcarman.clew.engine.handler.internal.UserValues;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import org.jwcarman.clew.engine.internal.SchemaViolation;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Maps a tool's return value to a {@link CallToolResult}; the one place that mapping lives.
 *
 * <p>Rules, in order: a {@code CallToolResult} passes through unchanged, except that a missing
 * {@code resultType} becomes {@code "complete"} (the spec requires it); any {@code CharSequence}
 * becomes one text block of its {@code toString()}; a {@code ContentBlock} becomes a one-block
 * list; a collection or array of content blocks becomes the content, in order; a stream or an
 * iterator is first drained into a list (and a stream closed); {@code null} (a {@code void} tool
 * included) becomes empty content; anything else becomes {@code structuredContent} plus one text
 * block holding the same JSON; a {@link ToolResult} likewise, except that its text, when it has
 * one, replaces the JSON text, and its {@code meta} becomes the result's {@code _meta}. Every
 * result clew builds has {@code resultType} {@code "complete"}. For a tool that has an output
 * schema, every value but a {@code CallToolResult} becomes {@code structuredContent}, text and
 * content blocks included; a {@code null} from one never reaches this class: the tools/call handler
 * reports it as a tool failure.
 *
 * <p>The user's values (a structured result, a {@link ToolError}'s details, and every {@code _meta}
 * value and the structured content of a returned {@code CallToolResult} or content block) are
 * written to JSON here, by the binding mapper, so the application's Jackson configuration applies
 * to them; the {@code CallToolResult} around them is written later by clew's own wire mapper.
 *
 * <p>With output validation on (off by default; meant for tests and CI), a result whose structured
 * content breaks the tool's output schema becomes an {@code isError} result saying {@value
 * #OUTPUT_MISMATCH}, and a warning names the tool and lists the violations.
 */
public final class ToolResultMapper {

  /** The {@code _meta} key under which an error's code and details are sent. */
  static final String ERROR_META_KEY = "org.jwcarman.clew/error";

  /** What the client is told when a tool fails in a way the model is not shown. */
  static final String GENERIC_FAILURE = "Tool execution failed";

  /** What the client is told when a structured result breaks its tool's output schema. */
  static final String OUTPUT_MISMATCH = "Tool result does not match its output schema";

  private static final Logger LOG = LoggerFactory.getLogger(ToolResultMapper.class);

  private final ObjectMapper binding;
  private final UserValues values;
  private final boolean validateOutput;

  /**
   * Creates a mapper that writes structured results, error details and the user's values inside a
   * returned result with {@code binding}; it does not validate results.
   */
  public ToolResultMapper(ObjectMapper binding) {
    this(binding, false);
  }

  /**
   * Creates a mapper, as {@link #ToolResultMapper(ObjectMapper)} does, that checks each structured
   * result against its tool's output schema when {@code validateOutput} is true.
   */
  public ToolResultMapper(ObjectMapper binding, boolean validateOutput) {
    this.binding = Objects.requireNonNull(binding, "binding");
    this.values = new UserValues(binding);
    this.validateOutput = validateOutput;
  }

  /** Whether structured results are checked against their tool's output schema. */
  public boolean validatesOutput() {
    return validateOutput;
  }

  /**
   * Maps the value the tool named {@code toolName} returned, as {@link #map(Object)} does, then
   * checks a successful result's structured content against {@code outputSchema}: a result that
   * breaks it, or has no structured content, becomes an {@code isError} result saying {@value
   * #OUTPUT_MISMATCH}, and a warning names the tool. A null {@code outputSchema} (no schema, or
   * validation off) checks nothing. A non-finite number in the structured content makes the result
   * the generic tool error, and a warning names the tool and where the number is.
   */
  CallToolResult map(
      Object returnValue,
      ResultShape.Kind declared,
      String toolName,
      SchemaValidator outputSchema) {
    CallToolResult result;
    try {
      result = map(returnValue, declared);
    } catch (NonFiniteNumber e) {
      LOG.warn(
          "Tool '{}' returned {}; the client was told only \"{}\". Return finite numbers, or throw"
              + " ClewToolException.",
          toolName,
          e.getMessage(),
          GENERIC_FAILURE);
      return error(GENERIC_FAILURE);
    }
    if (outputSchema == null || Boolean.TRUE.equals(result.isError())) {
      return result;
    }
    if (!(result.structuredContent() instanceof JsonNode structured)) {
      // A tool with an output schema must send structured results that conform to it.
      LOG.warn(
          "Tool '{}' returned a result with no structuredContent, although it has an output"
              + " schema; the client was told \"{}\"",
          toolName,
          OUTPUT_MISMATCH);
      return error(OUTPUT_MISMATCH);
    }
    List<SchemaViolation> violations = outputSchema.validate(structured);
    if (violations.isEmpty()) {
      return result;
    }
    LOG.atWarn()
        .setMessage(
            "Tool '{}' returned a result that does not match its output schema; the client was told"
                + " \"{}\":\n{}")
        .addArgument(toolName)
        .addArgument(OUTPUT_MISMATCH)
        .addArgument(() -> SchemaValidator.describe(violations))
        .log();
    return error(OUTPUT_MISMATCH);
  }

  /**
   * Maps the value a tool returned (null for none), judged by the value alone: a collection or
   * array is the result's content only when it holds at least one element and every element is a
   * content block.
   *
   * @throws IllegalArgumentException if the structured content holds a non-finite number (NaN or an
   *     infinity), which JSON cannot carry; the message says where
   */
  public CallToolResult map(Object returnValue) {
    return map(returnValue, ResultShape.Kind.UNTYPED);
  }

  /**
   * Maps the value a tool whose result is of shape {@code declared} returned. A tool that
   * advertises an output schema is {@link ResultShape.Kind#STRUCTURED}: every value but a {@code
   * CallToolResult} becomes {@code structuredContent}, text and content blocks included, since the
   * spec requires structured content conforming to the schema. Otherwise a collection or array is
   * the result's content always when the method declares one of content blocks, and else when it
   * holds at least one element and every element is a content block.
   */
  CallToolResult map(Object returnValue, ResultShape.Kind declared) {
    Object value = drained(returnValue);
    return switch (value) {
      case null -> CallToolResult.of();
      case CallToolResult passthrough -> complete(passthrough);
      case CharSequence text when declared != ResultShape.Kind.STRUCTURED ->
          CallToolResult.of(TextContent.of(text.toString()));
      case ContentBlock block when declared != ResultShape.Kind.STRUCTURED ->
          CallToolResult.of(values.content(block));
      case ToolResult<?> typed -> typed(typed);
      default -> {
        List<Object> elements = elements(value);
        yield elements != null && isContent(elements, declared)
            ? CallToolResult.of(
                elements.stream().map(element -> values.content((ContentBlock) element)).toList())
            : structured(value);
      }
    };
  }

  /**
   * {@code value} with a stream (closed afterwards, whether draining succeeds or throws) or an
   * iterator drained into a list, in order, as is a {@code ToolResult}'s value; any other value as
   * it is. See {@link ResultShape#isDrained} for what is drained.
   */
  static Object drained(Object value) {
    return switch (value) {
      case null -> null;
      case ToolResult<?> result -> {
        Object inner = drained(result.value());
        yield inner == result.value()
            ? result
            : new ToolResult<>(inner, result.text(), result.meta());
      }
      case Object other when !ResultShape.isDrained(other.getClass()) -> other;
      case BaseStream<?, ?> stream -> drainedStream(stream);
      case Iterator<?> iterator -> listOf(iterator);
      default -> value;
    };
  }

  private static List<Object> drainedStream(BaseStream<?, ?> stream) {
    // A stream may hold a resource, such as a JDBC cursor, so it is closed even when an element
    // fails.
    try (stream) {
      return listOf(stream.iterator());
    }
  }

  private static List<Object> listOf(Iterator<?> iterator) {
    List<Object> list = new ArrayList<>();
    iterator.forEachRemaining(list::add);
    return list;
  }

  /** The elements of a collection or an object array, in order; null for any other value. */
  static List<Object> elements(Object value) {
    return switch (value) {
      case Collection<?> collection -> new ArrayList<>(collection);
      case Object[] array -> Arrays.asList(array);
      default -> null;
    };
  }

  private static boolean isContent(List<Object> elements, ResultShape.Kind declared) {
    return switch (declared) {
      case CONTENT -> true;
      case STRUCTURED -> false;
      default -> !elements.isEmpty() && elements.stream().allMatch(ContentBlock.class::isInstance);
    };
  }

  /** Builds an {@code isError} result with one text block. */
  public static CallToolResult error(String message) {
    return CallToolResult.error(TextContent.of(message));
  }

  /**
   * Builds an {@code isError} result from a {@link ToolError}: one text block with the message and,
   * when the error has a code or details, {@code {"code": ..., "details": ...}} (nulls omitted)
   * under {@code _meta}, the details written by the binding mapper. It never uses {@code
   * structuredContent}, which must match the tool's output schema.
   *
   * @throws RuntimeException if the binding mapper cannot write the details
   */
  public CallToolResult error(ToolError error) {
    Map<String, Object> meta = null;
    if (error.code() != null || error.details() != null) {
      Map<String, Object> body = new LinkedHashMap<>();
      if (error.code() != null) {
        body.put("code", error.code());
      }
      if (error.details() != null) {
        body.put("details", binding.valueToTree(error.details()));
      }
      meta = Map.of(ERROR_META_KEY, body);
    }
    return new CallToolResult(
        meta, ResultType.COMPLETE, List.of(TextContent.of(error.message())), null, true);
  }

  /**
   * The returned result with {@code "complete"} for a missing {@code resultType}, and its user
   * values ({@code _meta} values, each block's {@code _meta}, structured content) written by the
   * binding mapper.
   */
  private CallToolResult complete(CallToolResult result) {
    return new CallToolResult(
        values.meta(result.meta()),
        result.resultType() == null ? ResultType.COMPLETE : result.resultType(),
        result.content() == null ? null : result.content().stream().map(values::content).toList(),
        finite(values.value(result.structuredContent())),
        result.isError());
  }

  /**
   * {@code value}, a JSON tree or null, once it is known to hold no non-finite number: the binding
   * mapper keeps a NaN or an infinity in the tree as a number, and the wire mapper would write it
   * as a string ({@code "NaN"}), which a number schema refuses.
   *
   * @throws NonFiniteNumber naming where the first one is
   */
  private static Object finite(Object value) {
    if (value instanceof JsonNode tree) {
      requireFinite(tree, "");
    }
    return value;
  }

  private static void requireFinite(JsonNode node, String at) {
    if ((node.isDouble() || node.isFloat()) && !Double.isFinite(node.doubleValue())) {
      throw new NonFiniteNumber(at, node);
    }
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        requireFinite(node.get(i), at + "/" + i);
      }
    } else if (node.isObject()) {
      node.properties()
          .forEach(member -> requireFinite(member.getValue(), at + "/" + escaped(member.getKey())));
    }
  }

  /** A member name as a JSON Pointer reference token (RFC 6901). */
  private static String escaped(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }

  /** Structured content holding a NaN or an infinity, which JSON cannot carry. */
  static final class NonFiniteNumber extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    NonFiniteNumber(String at, JsonNode number) {
      super(
          "a non-finite number (%s) at '%s' of its structured content, which JSON cannot carry"
              .formatted(number.doubleValue(), at));
    }
  }

  private CallToolResult structured(Object value) {
    return structured(value, null, null);
  }

  private CallToolResult typed(ToolResult<?> result) {
    return structured(result.value(), result.text(), values.meta(result.meta()));
  }

  private CallToolResult structured(Object value, String text, Map<String, Object> meta) {
    JsonNode tree = binding.valueToTree(value);
    requireFinite(tree, "");
    return new CallToolResult(
        meta,
        ResultType.COMPLETE,
        // The tree is already the value: its own JSON text, not a re-serialization that a mapper
        // feature such as root wrapping could change, is what the text block repeats.
        List.of(TextContent.of(text != null ? text : tree.toString())),
        tree,
        null);
  }
}
