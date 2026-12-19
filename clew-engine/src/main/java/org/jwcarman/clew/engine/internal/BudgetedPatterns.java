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

import com.networknt.schema.regex.RegularExpression;
import com.networknt.schema.regex.RegularExpressionFactory;
import java.io.Serial;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Compiles a schema's {@code pattern} keywords with the JDK's {@link Pattern}, matched under a step
 * budget so a catastrophically backtracking pattern cannot hang a request.
 *
 * <p>Each match reads its input through a {@link CharSequence} that counts {@code charAt} calls and
 * gives up after {@link #BUDGET}. A match that runs out does not match, so validation fails closed,
 * and the string is noted for the calling thread, so {@link SchemaValidator} can report it as too
 * costly rather than as a plain mismatch. A pattern the JDK cannot compile is collected in {@link
 * #invalid()} instead of thrown, so the schema can be rejected with every bad pattern named.
 *
 * <p>One instance serves one schema's compilation; its matchers are thread-safe.
 */
final class BudgetedPatterns implements RegularExpressionFactory {

  /**
   * The most characters one match may read: about a fifth of a second of backtracking, while a
   * linear pattern can still scan tens of megabytes.
   */
  static final long BUDGET = 50_000_000L;

  /** The strings whose match ran out of budget on this thread, during the current validation. */
  private static final ThreadLocal<Set<String>> EXHAUSTED = new ThreadLocal<>();

  private final long budget;
  private final List<String> invalid = new ArrayList<>();

  BudgetedPatterns() {
    this(BUDGET);
  }

  BudgetedPatterns(long budget) {
    this.budget = budget;
  }

  @Override
  public RegularExpression getRegularExpression(String regex) {
    Pattern pattern;
    try {
      pattern = Pattern.compile(regex);
    } catch (PatternSyntaxException e) {
      invalid.add(regex);
      return value -> false;
    }
    return value -> matches(pattern, value, budget);
  }

  /** The patterns that did not compile, in the order they were met. */
  List<String> invalid() {
    return List.copyOf(invalid);
  }

  /**
   * Whether {@code value} contains a match of {@code pattern} (JSON Schema patterns are not
   * anchored), found within {@code budget} character reads; false when the budget runs out.
   */
  static boolean matches(Pattern pattern, String value, long budget) {
    try {
      return pattern.matcher(new Budgeted(value, new long[] {budget})).find();
    } catch (BudgetExhausted e) {
      Set<String> exhausted = EXHAUSTED.get();
      if (exhausted == null) {
        exhausted = Collections.newSetFromMap(new IdentityHashMap<>());
        EXHAUSTED.set(exhausted);
      }
      exhausted.add(value);
      return false;
    }
  }

  /**
   * Returns the strings (by identity) whose match ran out of budget on this thread since the last
   * call, and forgets them; empty when none did.
   */
  static Set<String> takeExhausted() {
    Set<String> exhausted = EXHAUSTED.get();
    if (exhausted == null) {
      return Set.of();
    }
    EXHAUSTED.remove();
    return exhausted;
  }

  /** Thrown inside a match whose budget is spent; never escapes this class. */
  private static final class BudgetExhausted extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    BudgetExhausted() {
      super("regular expression budget exhausted", null, false, false);
    }
  }

  /** A view of a string whose reads draw on a budget shared with its subsequences. */
  private static final class Budgeted implements CharSequence {

    private final CharSequence value;
    private final long[] left;

    Budgeted(CharSequence value, long[] left) {
      this.value = value;
      this.left = left;
    }

    @Override
    public char charAt(int index) {
      if (--left[0] < 0) {
        throw new BudgetExhausted();
      }
      return value.charAt(index);
    }

    @Override
    public int length() {
      return value.length();
    }

    @Override
    public CharSequence subSequence(int start, int end) {
      return new Budgeted(value.subSequence(start, end), left);
    }

    @Override
    public String toString() {
      return value.toString();
    }
  }
}
