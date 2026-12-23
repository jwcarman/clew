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

import static org.jwcarman.clew.engine.internal.SchemaKeywords.ARRAY;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.EXCLUSIVE_MAXIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.EXCLUSIVE_MINIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.FORMAT;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MAXIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MINIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.OBJECT;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.PATTERN;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.STRING;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Negative;
import jakarta.validation.constraints.NegativeOrZero;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.lang.annotation.Annotation;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the keywords of the Jakarta Validation constraints on a tool method parameter into the
 * parameter's schema, the way the victools module does for a record component or getter, so both
 * give one schema. {@code @NotNull} adds nothing: whether a parameter is required is clew's rule.
 * Loaded only when the Jakarta Validation jar is on the class path.
 */
final class JakartaParameterKeywords {

  /** The constraints {@link #apply} writes a keyword for. */
  private static final Set<Class<? extends Annotation>> CONSTRAINTS =
      Set.of(
          NotBlank.class,
          NotEmpty.class,
          Size.class,
          Min.class,
          Max.class,
          DecimalMin.class,
          DecimalMax.class,
          Positive.class,
          PositiveOrZero.class,
          Negative.class,
          NegativeOrZero.class,
          Pattern.class,
          Email.class);

  private JakartaParameterKeywords() {}

  /** Whether {@code annotation} is a constraint that has a keyword. */
  static boolean hasKeyword(Annotation annotation) {
    return CONSTRAINTS.contains(annotation.annotationType());
  }

  /**
   * Writes the keywords of {@code annotations}, those of one value, into its {@code schema}.
   *
   * @param where what carries the annotations, as an error names it
   */
  static void apply(List<Annotation> annotations, String where, ObjectNode schema) {
    String type = AnnotationModules.typeOf(schema);
    int minimumSize = 0;
    int maximumSize = Integer.MAX_VALUE;
    boolean notEmpty = false;
    Pattern pattern = null;
    Email email = null;
    for (Annotation annotation : annotations) {
      switch (annotation) {
        case NotBlank _ -> notEmpty = STRING.equals(type);
        case NotEmpty _ -> notEmpty = true;
        case Size size -> {
          minimumSize = size.min();
          maximumSize = size.max();
        }
        case Min min -> schema.put(MINIMUM, BigDecimal.valueOf(min.value()));
        case Max max -> schema.put(MAXIMUM, BigDecimal.valueOf(max.value()));
        case DecimalMin min ->
            schema.put(min.inclusive() ? MINIMUM : EXCLUSIVE_MINIMUM, new BigDecimal(min.value()));
        case DecimalMax max ->
            schema.put(max.inclusive() ? MAXIMUM : EXCLUSIVE_MAXIMUM, new BigDecimal(max.value()));
        case Positive _ -> schema.put(EXCLUSIVE_MINIMUM, BigDecimal.ZERO);
        case PositiveOrZero _ -> schema.put(MINIMUM, BigDecimal.ZERO);
        case Negative _ -> schema.put(EXCLUSIVE_MAXIMUM, BigDecimal.ZERO);
        case NegativeOrZero _ -> schema.put(MAXIMUM, BigDecimal.ZERO);
        case Pattern found -> pattern = found;
        case Email found -> {
          schema.put(FORMAT, "email");
          email = found;
        }
        default -> {
          // Not a constraint that has a keyword.
        }
      }
    }
    if (STRING.equals(type)) {
      putPattern(where, schema, pattern, email);
    }
    if (type != null) {
      putLength(schema, type, minimumLength(minimumSize, notEmpty), maximumSize);
    }
  }

  /** Writes the limits on a value's size, those of bytes as limits on their base64 string. */
  private static void putLength(ObjectNode schema, String type, int minimum, int maximum) {
    boolean base64 = schema.path("contentEncoding").asString("").equals("base64");
    int shortest = base64 ? Base64Length.atLeast(minimum) : minimum;
    int longest = base64 ? Base64Length.atMost(maximum) : maximum;
    if (shortest > 0) {
      schema.put(lengthKeyword(type, "min"), shortest);
    }
    if (longest != Integer.MAX_VALUE) {
      schema.put(lengthKeyword(type, "max"), longest);
    }
  }

  /**
   * As the victools module: a positive {@code @Size} minimum, else the one non-emptiness implies.
   */
  static int minimumLength(int minimumSize, boolean notEmpty) {
    if (minimumSize > 0) {
      return minimumSize;
    }
    if (notEmpty) {
      return 1;
    }
    return 0;
  }

  /**
   * As the victools module, for a string: the {@code @Pattern}, else a non-default
   * {@code @Email(regexp)}, anchored to keep Jakarta's whole-value meaning.
   */
  private static void putPattern(String where, ObjectNode schema, Pattern pattern, Email email) {
    if (pattern != null) {
      schema.put(PATTERN, JakartaPatterns.anchored(pattern.regexp(), pattern.flags(), where));
    } else if (email != null && !AnchoredJakartaModule.ANY.equals(email.regexp())) {
      schema.put(PATTERN, JakartaPatterns.anchored(email.regexp(), email.flags(), where));
    }
  }

  /** The length keyword of the schema's type: characters, items or properties. */
  private static String lengthKeyword(String type, String bound) {
    String unit =
        switch (type) {
          case ARRAY -> "Items";
          case OBJECT -> "Properties";
          default -> "Length";
        };
    return bound + unit;
  }
}
