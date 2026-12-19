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

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.VariableReference;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;

/**
 * Tells, once at startup, whether a {@code @PreAuthorize} expression reads the handler's arguments,
 * which a list cannot supply. It walks the parsed expression's syntax tree for a variable naming a
 * parameter, or one of the positional names {@code p<n>} and {@code a<n>}, with {@code n} a
 * parameter's position.
 */
final class ArgumentReferences {

  private static final SpelExpressionParser PARSER = new SpelExpressionParser();

  private static final Pattern POSITIONAL = Pattern.compile("[pa](\\d{1,9})");

  private ArgumentReferences() {}

  /**
   * Returns whether {@code expression} reads an argument. An expression that does not parse on its
   * own, such as an unexpanded template, counts as reading one: it can be decided only at the call.
   *
   * @param expression the expression, as Spring will evaluate it
   * @param parameterNames the names an expression may use for the handler's parameters, in order
   * @return true if the expression may depend on the call's arguments
   */
  static boolean references(String expression, List<String> parameterNames) {
    SpelExpression parsed;
    try {
      parsed = PARSER.parseRaw(expression);
    } catch (ParseException _) {
      return true;
    }
    return references(parsed.getAST(), parameterNames);
  }

  private static boolean references(SpelNode node, List<String> parameterNames) {
    if (node instanceof VariableReference && namesParameter(variableName(node), parameterNames)) {
      return true;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      if (references(node.getChild(i), parameterNames)) {
        return true;
      }
    }
    return false;
  }

  /** A variable reference prints itself as {@code #name}. */
  private static String variableName(SpelNode node) {
    return node.toStringAST().substring(1);
  }

  private static boolean namesParameter(String name, List<String> parameterNames) {
    if (parameterNames.contains(name)) {
      return true;
    }
    Matcher positional = POSITIONAL.matcher(name);
    return positional.matches() && Integer.parseInt(positional.group(1)) < parameterNames.size();
  }
}
