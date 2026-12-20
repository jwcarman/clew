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
import com.networknt.schema.ExecutionConfig;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.ExecutionContextCustomizer;
import com.networknt.schema.OutputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.AnnotationKeyword;
import com.networknt.schema.path.PathType;
import com.networknt.schema.resource.SchemaLoader;
import java.io.Serial;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jwcarman.clew.engine.LogSafe;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * A JSON Schema (draft 2020-12 unless the schema names another dialect), compiled once, that lists
 * every way a value breaks it.
 *
 * <p>Compiling never touches the network or the file system: a {@code $ref} that is not inside the
 * schema itself fails compilation, as does a reference to a missing local definition or a {@code
 * pattern} the JDK cannot compile. {@code format} is asserted, not just annotated. All patterns of
 * one validation share one step budget (see {@link BudgetedPatterns}); running out is the violation
 * {@value #TOO_COSTLY}, never a silent pass. The work of one validation is bounded too: it stops
 * once one list of errors reaches {@value #MAX_ERRORS}, or {@value #MAX_WORK} errors were built in
 * all ({@value #TOO_MANY}), and a check that overflows the stack is {@value #TOO_LARGE}. Messages
 * are in English, whatever the default locale.
 *
 * <p>A compiled validator is immutable and thread-safe.
 */
public final class SchemaValidator {

  /** The message of a call whose patterns ran out of their step budget. */
  public static final String TOO_COSTLY = "pattern too costly to evaluate";

  /** The message of a number too large for a double, which parses as infinity. */
  public static final String OUT_OF_RANGE = "number is out of range";

  /**
   * The message of a call that stopped after {@value #MAX_ERRORS} errors, so that a huge failing
   * value cannot exhaust memory or time; the violations found until then follow it.
   */
  public static final String TOO_MANY = "too many violations; checking stopped";

  /** The message of a call whose check overflowed the stack (a huge value for some formats). */
  public static final String TOO_LARGE = "value too large to check";

  /**
   * The most errors one list of a validation holds before the validation stops with {@value
   * #TOO_MANY}: the call's own list, or the list of one {@code anyOf}, {@code oneOf}, {@code not}
   * or {@code if} branch, which is thrown away when the branch's outcome is known. Errors of
   * branches already thrown away do not count, so a large valid value is never refused; a value one
   * of whose branches fails more than this many times is refused, failing closed.
   */
  public static final int MAX_ERRORS = 10_000;

  /**
   * The most errors one validation builds in all, those of branches thrown away included, before it
   * stops with {@value #TOO_MANY}: bounds the work on a value whose branches fail over and over. A
   * valid value that makes discarded branches fail more often than this is refused, failing closed.
   */
  public static final int MAX_WORK = 100 * MAX_ERRORS;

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

  /** The execution settings the registry's own context would have, for {@link Bounded}. */
  private static final ExecutionConfig EXECUTION =
      ExecutionConfig.builder().locale(Locale.ENGLISH).formatAssertionsEnabled(true).build();

  private static final ExecutionContextCustomizer AS_IS =
      (context, schemaContext) -> {
        // The context is configured when it is made.
      };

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
   * <p>Several things fail closed whatever the schema says. A number too large for a double (such
   * as {@code 1e400}, which parses as infinity) is {@value #OUT_OF_RANGE}; so is a number the
   * library cannot convert to compare with a bound (such as {@code 1e19} against an integer {@code
   * minimum}), which makes that the call's only violation. All patterns of one call share one step
   * budget; when it runs out, the call has one {@value #TOO_COSTLY} violation, first, in place of
   * the pattern mismatches it caused, even where the pattern sat under {@code not}, {@code
   * patternProperties} or {@code if}. A call that fills one list of errors (its own or a branch's)
   * to {@value #MAX_ERRORS}, or builds {@value #MAX_WORK} errors in all, stops: {@value #TOO_MANY}
   * comes first, then what was found until then. A check that overflows the stack makes the call's
   * only violation {@value #TOO_LARGE}.
   */
  public List<SchemaViolation> validate(JsonNode instance) {
    Bounded context = new Bounded();
    List<Error> errors = context.getErrors();
    boolean exhausted;
    boolean stopped = false;
    BudgetedPatterns.Budget outer = BudgetedPatterns.begin(budget);
    try {
      schema.validate(context, instance, OutputFormat.DEFAULT, AS_IS);
    } catch (TooManyErrors _) {
      stopped = true;
    } catch (JacksonException _) {
      // networknt converts a number to compare it with a bound, which fails past a long's range
      // (1e19 against an integer minimum, say).
      return List.of(new SchemaViolation("", OUT_OF_RANGE));
    } catch (StackOverflowError _) {
      // Thrown by networknt's own recursive format checks (hostname, uri-template) on a huge value.
      return List.of(new SchemaViolation("", TOO_LARGE));
    } finally {
      exhausted = BudgetedPatterns.end(outer);
    }
    boolean nonFinite = hasNonFinite(instance);
    if (errors.isEmpty() && !exhausted && !nonFinite && !stopped) {
      return List.of();
    }
    if (errors.size() > MAX_ERRORS) {
      // A failed anyOf or oneOf appends its branches' errors without addError; keep the bound.
      errors = errors.subList(0, MAX_ERRORS);
      stopped = true;
    }
    Set<String> alternatives = alternativePaths(errors);
    List<SchemaViolation> violations = new ArrayList<>(errors.size() + 2);
    for (Error error : errors) {
      if (!(exhausted && PATTERN.equals(error.getKeyword()))
          && !underAlternative(error, alternatives)
          && !nonFiniteType(error)) {
        violations.add(new SchemaViolation(pointer(error), error.getMessage()));
      }
    }
    if (nonFinite && !addNonFinite(instance, "", violations)) {
      stopped = true;
    }
    if (stopped) {
      violations.addFirst(new SchemaViolation("", TOO_MANY));
    }
    if (exhausted) {
      violations.addFirst(new SchemaViolation(firstPatternPointer(errors), TOO_COSTLY));
    }
    return List.copyOf(violations);
  }

  /**
   * The evaluation paths of the failed {@code oneOf} and {@code anyOf} keywords in {@code errors}.
   */
  private static Set<String> alternativePaths(List<Error> errors) {
    Set<String> alternatives = new HashSet<>();
    for (Error error : errors) {
      if (ALTERNATIVES.contains(error.getKeyword())) {
        alternatives.add(error.getEvaluationPath().toString() + "/");
      }
    }
    return alternatives;
  }

  /**
   * The pointer of the first pattern mismatch in {@code errors}, or the root when there is none.
   */
  private static String firstPatternPointer(List<Error> errors) {
    for (Error error : errors) {
      if (PATTERN.equals(error.getKeyword())) {
        return pointer(error);
      }
    }
    return "";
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

  /**
   * Adds an {@value #OUT_OF_RANGE} violation for each non-finite number in {@code node}, up to
   * {@value #MAX_ERRORS} violations in all.
   *
   * @return false when it stopped at that bound
   */
  private static boolean addNonFinite(JsonNode node, String at, List<SchemaViolation> violations) {
    if (violations.size() >= MAX_ERRORS) {
      return false;
    }
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> property : node.properties()) {
        if (!addNonFinite(property.getValue(), at + "/" + escape(property.getKey()), violations)) {
          return false;
        }
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        if (!addNonFinite(node.get(i), at + "/" + i, violations)) {
          return false;
        }
      }
    } else if (isNonFinite(node)) {
      violations.add(new SchemaViolation(at, OUT_OF_RANGE));
    }
    return true;
  }

  /** Whether {@code node} is a number a double cannot hold, such as {@code 1E+999999999}. */
  private static boolean isNonFinite(JsonNode node) {
    if (!node.isFloatingPointNumber()) {
      return false;
    }
    try {
      return !Double.isFinite(node.doubleValue());
    } catch (JacksonException _) {
      // A decimal past a double's range refuses to convert rather than becoming infinity.
      return true;
    }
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

  /**
   * Whether {@code error} is a {@code const} mismatch under one of the failed alternatives, each a
   * path ending in {@code /}: each of the error path's own prefixes is looked up, so the cost grows
   * with the path's length, not with the number of alternatives.
   */
  private static boolean underAlternative(Error error, Set<String> alternatives) {
    if (!CONST.equals(error.getKeyword()) || alternatives.isEmpty()) {
      return false;
    }
    String path = error.getEvaluationPath().toString();
    for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
      if (alternatives.contains(path.substring(0, slash + 1))) {
        return true;
      }
    }
    return false;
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

  /**
   * A networknt execution context that stops once the list being filled holds {@value #MAX_ERRORS}
   * errors, or once {@value #MAX_WORK} errors were built in all. networknt gives each {@code
   * anyOf}, {@code oneOf}, {@code not} and {@code if} branch a list of its own and drops it when
   * the branch is decided, so bounding each live list bounds memory without refusing a large valid
   * value for errors that were thrown away; the total bounds time. A failed {@code anyOf} or {@code
   * oneOf} appends its branches' errors to the outer list directly, then puts that list back with
   * {@link #setErrors}, where it is checked too.
   */
  private static final class Bounded extends ExecutionContext {

    private int built;

    Bounded() {
      super(EXECUTION);
    }

    @Override
    public void addError(Error error) {
      if (++built > MAX_WORK || getErrors().size() >= MAX_ERRORS) {
        throw new TooManyErrors();
      }
      super.addError(error);
    }

    @Override
    public void setErrors(List<Error> errors) {
      super.setErrors(errors);
      if (errors.size() > MAX_ERRORS) {
        throw new TooManyErrors();
      }
    }
  }

  /** Thrown inside a validation that built too many errors; never escapes this class. */
  private static final class TooManyErrors extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    TooManyErrors() {
      super("too many schema violations", null, false, false);
    }
  }
}
