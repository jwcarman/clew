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
package org.jwcarman.clew.autoconfigure.security;

import java.util.Set;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.VariableReference;
import org.springframework.expression.spel.standard.SpelExpressionParser;

/**
 * Tells, once at startup, whether a {@code @PreAuthorize} expression may read the handler's
 * arguments, which a list cannot supply. It fails closed: any variable other than {@code #this} and
 * {@code #root} counts as an argument, since Spring's method-security evaluation context defines no
 * other variables, and an argument's name may come from {@code @P}, Spring Data's {@code @Param},
 * an interface method or a custom parameter name discoverer.
 */
final class ArgumentReferences {

  private static final SpelExpressionParser PARSER = new SpelExpressionParser();

  /** The variables SpEL itself defines, as a variable reference prints them. */
  private static final Set<String> BUILT_IN = Set.of("#this", "#root");

  private ArgumentReferences() {}

  /**
   * Returns whether {@code expression} may read an argument. An expression that does not parse on
   * its own, such as an unexpanded template, counts as reading one: it can be decided only at the
   * call.
   *
   * @param expression the expression, as Spring will evaluate it
   * @return true if the expression may depend on the call's arguments
   */
  static boolean references(String expression) {
    try {
      return references(PARSER.parseRaw(expression).getAST());
    } catch (ParseException _) {
      return true;
    }
  }

  private static boolean references(SpelNode node) {
    if (node instanceof VariableReference && !BUILT_IN.contains(node.toStringAST())) {
      return true;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      if (references(node.getChild(i))) {
        return true;
      }
    }
    return false;
  }
}
