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
import com.networknt.schema.path.PathType;
import com.networknt.schema.resource.SchemaLoader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jwcarman.clew.engine.LogSafe;
import tools.jackson.databind.JsonNode;

/**
 * A JSON Schema (draft 2020-12 unless the schema names another dialect), compiled once, that lists
 * every way a value breaks it.
 *
 * <p>Compiling never touches the network or the file system: a {@code $ref} that is not inside the
 * schema itself fails compilation, as does a reference to a missing local definition or a {@code
 * pattern} the JDK cannot compile. {@code format} is asserted, not just annotated. All patterns of
 * one validation share one step budget (see {@link BudgetedPatterns}); running out is the violation
 * {@value #TOO_COSTLY}, never a silent pass. Messages are in English, whatever the default locale.
 *
 * <p>A compiled validator is immutable and thread-safe.
 */
public final class SchemaValidator {

  /** The message of a call whose patterns ran out of their step budget. */
  public static final String TOO_COSTLY = "pattern too costly to evaluate";

  /** The message of a number too large for a double, which parses as infinity. */
  public static final String OUT_OF_RANGE = "number is out of range";

  /** The most violations {@link #describe(List)} lists. */
  public static final int MAX_LINES = 20;

  /** The most characters of one violation line {@link #describe(List)} keeps. */
  public static final int MAX_LINE_LENGTH = 200;

  private static final String PATTERN = "pattern";
  private static final String CONST = "const";
  private static final String TYPE = "type";

  private static final Set<String> ALTERNATIVES = Set.of("oneOf", "anyOf");

  /**
   * Draft 2020-12, with a keyword it does not know (such as {@code x-mcp-header}) kept as an
   * annotation, as the specification asks, without the validator's warning for each one.
   */
  private static final Dialect DIALECT =
      Dialect.builder(Dialects.getDraft202012())
          .unknownKeywordFactory((keyword, context) -> new AnnotationKeyword(keyword))
          .build();

  private final Schema schema;
  private final long budget;

  private SchemaValidator(Schema schema, long budget) {
    this.schema = schema;
    this.budget = budget;
  }

  /**
   * Compiles {@code schema} with the default pattern budget.
   *
   * @throws IllegalArgumentException saying why the schema cannot be used
   */
  public static SchemaValidator compile(JsonNode schema) {
    return compile(schema, BudgetedPatterns.BUDGET);
  }

  /**
   * Compiles {@code schema} with all the patterns of one call limited to {@code budget} character
   * reads between them.
   */
  static SchemaValidator compile(JsonNode schema, long budget) {
    BudgetedPatterns patterns = new BudgetedPatterns();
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
      patterns.compiled();
      throw new IllegalArgumentException("the validator rejects the schema: " + e.getMessage(), e);
    }
    patterns.compiled();
    List<String> invalid = patterns.invalid();
    if (!invalid.isEmpty()) {
      throw new IllegalArgumentException(
          "the schema has a pattern the JDK cannot compile: " + String.join(", ", invalid));
    }
    return new SchemaValidator(compiled, budget);
  }

  /**
   * Returns every violation of the schema by {@code instance}, in the validator's order; empty when
   * it is valid. A failed {@code oneOf} or {@code anyOf} is reported once: the {@code const}
   * mismatches of its alternatives, which only repeat it, are left out.
   *
   * <p>Two things fail closed whatever the schema says. A number too large for a double (such as
   * {@code 1e400}, which parses as infinity) is {@value #OUT_OF_RANGE}. All patterns of one call
   * share one step budget; when it runs out, the call has one {@value #TOO_COSTLY} violation,
   * first, in place of the pattern mismatches it caused, even where the pattern sat under {@code
   * not}, {@code patternProperties} or {@code if}.
   */
  public List<SchemaViolation> validate(JsonNode instance) {
    List<Error> errors;
    boolean exhausted;
    BudgetedPatterns.Budget outer = BudgetedPatterns.begin(budget);
    try {
      errors = schema.validate(instance);
    } finally {
      exhausted = BudgetedPatterns.end(outer);
    }
    boolean nonFinite = hasNonFinite(instance);
    if (errors.isEmpty() && !exhausted && !nonFinite) {
      return List.of();
    }
    Set<String> alternatives = new HashSet<>();
    for (Error error : errors) {
      if (ALTERNATIVES.contains(error.getKeyword())) {
        alternatives.add(error.getEvaluationPath().toString() + "/");
      }
    }
    List<SchemaViolation> violations = new ArrayList<>(errors.size() + 1);
    String costly = null;
    for (Error error : errors) {
      if (exhausted && PATTERN.equals(error.getKeyword())) {
        costly = costly == null ? pointer(error) : costly;
      } else if (!underAlternative(error, alternatives) && !nonFiniteType(error)) {
        violations.add(new SchemaViolation(pointer(error), error.getMessage()));
      }
    }
    if (nonFinite) {
      addNonFinite(instance, "", violations);
    }
    if (exhausted) {
      violations.addFirst(new SchemaViolation(costly == null ? "" : costly, TOO_COSTLY));
    }
    return List.copyOf(violations);
  }

  /** Whether {@code node} is, or holds, a number that is not finite. */
  private static boolean hasNonFinite(JsonNode node) {
    if (node.isContainer()) {
      for (JsonNode child : node) {
        if (hasNonFinite(child)) {
          return true;
        }
      }
      return false;
    }
    return isNonFinite(node);
  }

  /** Adds an {@value #OUT_OF_RANGE} violation for each non-finite number in {@code node}. */
  private static void addNonFinite(JsonNode node, String at, List<SchemaViolation> violations) {
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> property : node.properties()) {
        addNonFinite(property.getValue(), at + "/" + escape(property.getKey()), violations);
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        addNonFinite(node.get(i), at + "/" + i, violations);
      }
    } else if (isNonFinite(node)) {
      violations.add(new SchemaViolation(at, OUT_OF_RANGE));
    }
  }

  private static boolean isNonFinite(JsonNode node) {
    return node.isFloatingPointNumber() && !Double.isFinite(node.doubleValue());
  }

  /** A type mismatch reported for a non-finite number, which {@value #OUT_OF_RANGE} replaces. */
  private static boolean nonFiniteType(Error error) {
    JsonNode instance = error.getInstanceNode();
    return TYPE.equals(error.getKeyword()) && instance != null && isNonFinite(instance);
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
}
