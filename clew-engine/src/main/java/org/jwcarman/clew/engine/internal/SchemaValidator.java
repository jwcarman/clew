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
package org.jwcarman.clew.engine.internal;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.AnnotationKeyword;
import com.networknt.schema.path.NodePath;
import com.networknt.schema.path.PathType;
import com.networknt.schema.resource.SchemaLoader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jwcarman.clew.engine.LogSafe;
import tools.jackson.databind.JsonNode;

/**
 * A JSON Schema (draft 2020-12 unless the schema names another dialect), compiled once, that lists
 * every way a value breaks it.
 *
 * <p>Compiling never touches the network or the file system: a {@code $ref} that is not inside the
 * schema itself fails compilation, as does a reference to a missing local definition or a {@code
 * pattern} the JDK cannot compile. {@code format} is asserted, not just annotated. Patterns run
 * under a step budget (see {@link BudgetedPatterns}); a match that runs out is the violation
 * {@value #TOO_COSTLY}, never a silent pass. Messages are in English, whatever the default locale.
 *
 * <p>A compiled validator is immutable and thread-safe.
 */
public final class SchemaValidator {

  /** The message of a {@code pattern} too costly to evaluate against a value. */
  public static final String TOO_COSTLY = "pattern too costly to evaluate";

  /** The most violations {@link #describe(List)} lists. */
  public static final int MAX_LINES = 20;

  /** The most characters of one violation line {@link #describe(List)} keeps. */
  public static final int MAX_LINE_LENGTH = 200;

  private static final String PATTERN = "pattern";
  private static final String CONST = "const";
  private static final String TYPE = "type";
  private static final String NUMBER = "number";
  private static final Set<String> ALTERNATIVES = Set.of("oneOf", "anyOf");

  /** The keywords that bound a number, which the validator skips for an overflowed one. */
  private static final List<String> NUMERIC_BOUNDS =
      List.of("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf");

  /**
   * Draft 2020-12, with a keyword it does not know (such as {@code x-mcp-header}) kept as an
   * annotation, as the specification asks, without the validator's warning for each one.
   */
  private static final Dialect DIALECT =
      Dialect.builder(Dialects.getDraft202012())
          .unknownKeywordFactory((keyword, context) -> new AnnotationKeyword(keyword))
          .build();

  private final Schema schema;
  private final JsonNode document;

  private SchemaValidator(Schema schema, JsonNode document) {
    this.schema = schema;
    this.document = document;
  }

  /**
   * Compiles {@code schema} with the default pattern budget.
   *
   * @throws IllegalArgumentException saying why the schema cannot be used
   */
  public static SchemaValidator compile(JsonNode schema) {
    return compile(schema, BudgetedPatterns.BUDGET);
  }

  /** Compiles {@code schema} with patterns limited to {@code budget} character reads per match. */
  static SchemaValidator compile(JsonNode schema, long budget) {
    BudgetedPatterns patterns = new BudgetedPatterns(budget);
    SchemaRegistry registry =
        SchemaRegistry.withDefaultDialect(
            DIALECT,
            builder ->
                builder
                    // No resource loader that fetches: remote and file references never resolve.
                    .schemaLoader(SchemaLoader.builder().build())
                    .schemaRegistryConfig(
                        SchemaRegistryConfig.builder()
                            .regularExpressionFactory(patterns)
                            .formatAssertionsEnabled(true)
                            .pathType(PathType.JSON_POINTER)
                            .locale(Locale.ENGLISH)
                            .build()));
    Schema compiled;
    try {
      compiled = registry.getSchema(schema);
      // References resolve lazily; resolve them all now, so a bad one fails here, not on a call.
      compiled.initializeValidators();
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("the validator rejects the schema: " + e.getMessage(), e);
    }
    List<String> invalid = patterns.invalid();
    if (!invalid.isEmpty()) {
      throw new IllegalArgumentException(
          "the schema has a pattern the JDK cannot compile: " + String.join(", ", invalid));
    }
    return new SchemaValidator(compiled, schema);
  }

  /**
   * Returns every violation of the schema by {@code instance}, in the validator's order; empty when
   * it is valid. A failed {@code oneOf} or {@code anyOf} is reported once: the {@code const}
   * mismatches of its alternatives, which only repeat it, are left out.
   */
  public List<SchemaViolation> validate(JsonNode instance) {
    List<Error> errors;
    Set<String> exhausted;
    try {
      errors = schema.validate(instance);
    } finally {
      exhausted = BudgetedPatterns.takeExhausted();
    }
    if (errors.isEmpty()) {
      return List.of();
    }
    Set<String> alternatives = new HashSet<>();
    for (Error error : errors) {
      if (ALTERNATIVES.contains(error.getKeyword())) {
        alternatives.add(error.getEvaluationPath().toString() + "/");
      }
    }
    List<SchemaViolation> violations = new ArrayList<>(errors.size());
    for (Error error : errors) {
      if (!underAlternative(error, alternatives) && !overflowedNumber(error, document)) {
        violations.add(new SchemaViolation(pointer(error), message(error, exhausted)));
      }
    }
    return List.copyOf(violations);
  }

  /**
   * One line per violation, {@code <pointer>: <message>} ({@code (root)} for the root), made safe
   * to show and log with {@link LogSafe} and cut to {@value #MAX_LINE_LENGTH} characters (an
   * ellipsis marks a cut); at most {@value #MAX_LINES} lines, then {@code …and N more}.
   */
  public static String describe(List<SchemaViolation> violations) {
    StringBuilder text = new StringBuilder();
    int shown = Math.min(violations.size(), MAX_LINES);
    for (int i = 0; i < shown; i++) {
      SchemaViolation violation = violations.get(i);
      if (i > 0) {
        text.append('\n');
      }
      String where = violation.pointer().isEmpty() ? "(root)" : violation.pointer();
      text.append(LogSafe.clientString(where + ": " + violation.message(), MAX_LINE_LENGTH));
    }
    if (violations.size() > shown) {
      text.append("\n…and ").append(violations.size() - shown).append(" more");
    }
    return text.toString();
  }

  /**
   * Whether the error is a {@code number} type mismatch only because the parser overflowed a JSON
   * number too large for a double (such as {@code 1e400}) to infinity: the text was a number, and
   * binding takes it as one, so an unbounded {@code number} accepts it. The validator skips the
   * numeric bounds of such a value, so where the schema has one the mismatch stands, failing
   * closed.
   */
  private static boolean overflowedNumber(Error error, JsonNode document) {
    JsonNode instance = error.getInstanceNode();
    if (!TYPE.equals(error.getKeyword())
        || instance == null
        || !instance.isFloatingPointNumber()
        || Double.isFinite(instance.doubleValue())) {
      return false;
    }
    JsonNode types = error.getSchemaNode();
    boolean number =
        types != null
            && (NUMBER.equals(types.asString(""))
                || types.valueStream().anyMatch(type -> NUMBER.equals(type.asString(""))));
    if (!number) {
      return false;
    }
    NodePath keyword = error.getSchemaLocation().getFragment();
    JsonNode subschema =
        keyword == null || keyword.getParent() == null
            ? null
            : document.at(keyword.getParent().toString());
    return subschema != null
        && subschema.isObject()
        && NUMERIC_BOUNDS.stream().noneMatch(subschema::has);
  }

  private static boolean underAlternative(Error error, Set<String> alternatives) {
    if (!CONST.equals(error.getKeyword()) || alternatives.isEmpty()) {
      return false;
    }
    String path = error.getEvaluationPath().toString();
    return alternatives.stream().anyMatch(path::startsWith);
  }

  /**
   * The pointer of the value at fault: for a keyword about one property ({@code required}, {@code
   * additionalProperties} and the like), that property's, so a missing one is named.
   */
  private static String pointer(Error error) {
    String location = error.getInstanceLocation().toString();
    String property = error.getProperty();
    return property == null ? location : location + "/" + escape(property);
  }

  /** Escapes a property name as a JSON Pointer token (RFC 6901). */
  private static String escape(String token) {
    return token.replace("~", "~0").replace("/", "~1");
  }

  private static String message(Error error, Set<String> exhausted) {
    if (PATTERN.equals(error.getKeyword())
        && !exhausted.isEmpty()
        && error.getInstanceNode() != null
        && exhausted.contains(error.getInstanceNode().asString())) {
      return TOO_COSTLY;
    }
    return error.getMessage();
  }
}
