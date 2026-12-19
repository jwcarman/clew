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
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Compiles a schema's {@code pattern} keywords with the JDK's {@link Pattern}, matched under a step
 * budget so a catastrophically backtracking pattern cannot hang a request.
 *
 * <p>The budget belongs to one validation ({@link #begin(long)} to {@link #end()}, on the calling
 * thread), and every match in it draws on it: each match reads its input through a {@link
 * CharSequence} that counts {@code charAt} calls, so a call holding many costly strings spends one
 * budget, not one each. A match that runs out, or overflows the stack in the JDK's recursive
 * matcher, does not match and marks the validation exhausted; once exhausted, every later match
 * fails at once. {@link SchemaValidator} then reports the call as too costly, whatever keyword the
 * pattern sat under, so exhaustion never passes silently.
 *
 * <p>While the schema compiles, a pattern the JDK cannot compile is collected in {@link #invalid()}
 * instead of thrown, so the schema can be rejected with every bad pattern named. After {@link
 * #compiled()}, the only patterns compiled are values checked by {@code format: regex}; a bad one
 * throws, which that format reports as a violation, and nothing is kept. Such a value longer than
 * {@value #MAX_CLIENT_REGEX} characters is refused the same way without compiling it: the JDK's
 * compile time grows faster than the pattern's length.
 *
 * <p>One instance serves one schema; its matchers are thread-safe.
 */
final class BudgetedPatterns implements RegularExpressionFactory {

  /**
   * The most characters one validation's matches may read in all: about a fifth of a second of
   * backtracking, while a linear pattern can still scan tens of megabytes.
   */
  static final long BUDGET = 50_000_000L;

  /**
   * The longest value {@code format: regex} compiles: far beyond a hand-written pattern, and
   * compiled in well under a millisecond.
   */
  static final int MAX_CLIENT_REGEX = 1_000;

  /** The budget of the validation running on this thread, or none. */
  private static final ThreadLocal<Budget> CURRENT = new ThreadLocal<>();

  private final List<String> invalid = new ArrayList<>();
  private volatile boolean compiling = true;

  @Override
  public RegularExpression getRegularExpression(String regex) {
    if (!compiling && regex.length() > MAX_CLIENT_REGEX) {
      // A value checked by format: regex; refused before the JDK spends superlinear time on it.
      throw new PatternSyntaxException("longer than " + MAX_CLIENT_REGEX + " characters", "", -1);
    }
    Pattern pattern;
    try {
      pattern = compile(regex);
    } catch (PatternSyntaxException e) {
      if (!compiling) {
        // A value checked by format: regex; the format reports the throw as a violation.
        throw e;
      }
      invalid.add(regex);
      return value -> false;
    }
    return value -> matches(pattern, value);
  }

  /** Compiles {@code regex}; one too deeply nested for the JDK's recursive parser is invalid. */
  private static Pattern compile(String regex) {
    try {
      return Pattern.compile(regex);
    } catch (StackOverflowError e) {
      throw new PatternSyntaxException("too deeply nested", "", -1);
    }
  }

  /** Ends compilation: from now on a pattern that does not compile throws and is not kept. */
  void compiled() {
    compiling = false;
  }

  /** The schema's patterns that did not compile, in the order they were met. */
  List<String> invalid() {
    return List.copyOf(invalid);
  }

  /**
   * Starts a validation on this thread, with {@code budget} character reads for all its matches. A
   * validation nested inside another gets a budget of its own.
   *
   * @return the budget of the validation this one interrupts (none when it is the outermost), to
   *     give back to {@link #end(Budget)}
   */
  static Budget begin(long budget) {
    Budget previous = CURRENT.get();
    CURRENT.set(new Budget(budget));
    return previous;
  }

  /**
   * Ends this thread's innermost validation and restores the one it interrupted.
   *
   * @param previous what {@link #begin(long)} returned
   * @return whether any match in the ended validation ran out of budget or overflowed the stack
   */
  static boolean end(Budget previous) {
    Budget budget = CURRENT.get();
    if (previous == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(previous);
    }
    return budget != null && budget.exhausted;
  }

  /**
   * Whether {@code value} contains a match of {@code pattern} (JSON Schema patterns are not
   * anchored), found within what is left of this thread's budget; false, marking the budget
   * exhausted, when it runs out. With no validation running on this thread there is no budget to
   * spend, so nothing matches: the call fails closed.
   */
  static boolean matches(Pattern pattern, String value) {
    Budget budget = CURRENT.get();
    if (budget == null || budget.exhausted) {
      return false;
    }
    try {
      return pattern.matcher(new Budgeted(value, budget)).find();
    } catch (BudgetExhausted | StackOverflowError e) {
      budget.exhausted = true;
      return false;
    }
  }

  /** What is left of one validation's reads, and whether it ran out. Confined to one thread. */
  static final class Budget {
    private long left;
    private boolean exhausted;

    Budget(long left) {
      this.left = left;
    }
  }

  /** Thrown inside a match whose budget is spent; never escapes this class. */
  private static final class BudgetExhausted extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    BudgetExhausted() {
      super("regular expression budget exhausted", null, false, false);
    }
  }

  /** A view of a string whose reads draw on a validation's budget. */
  private static final class Budgeted implements CharSequence {

    private final CharSequence value;
    private final Budget budget;

    Budgeted(CharSequence value, Budget budget) {
      this.value = value;
      this.budget = budget;
    }

    @Override
    public char charAt(int index) {
      if (--budget.left < 0) {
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
      return new Budgeted(value.subSequence(start, end), budget);
    }

    @Override
    public String toString() {
      return value.toString();
    }
  }
}
