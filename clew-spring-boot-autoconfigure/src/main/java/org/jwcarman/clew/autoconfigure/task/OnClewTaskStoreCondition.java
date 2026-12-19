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
package org.jwcarman.clew.autoconfigure.task;

import static org.jwcarman.clew.autoconfigure.task.ClewTaskStores.JDBC;
import static org.jwcarman.clew.autoconfigure.task.ClewTaskStores.PROPERTY;
import static org.jwcarman.clew.autoconfigure.task.ClewTaskStores.REDIS;

import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/** The condition behind {@link ConditionalOnClewTaskStore}. */
class OnClewTaskStoreCondition extends SpringBootCondition {

  @Override
  public ConditionOutcome getMatchOutcome(
      ConditionContext context, AnnotatedTypeMetadata metadata) {
    Map<String, Object> attributes =
        metadata.getAnnotationAttributes(ConditionalOnClewTaskStore.class.getName());
    String wanted = attributes == null ? null : (String) attributes.get("value");
    if (!REDIS.equals(wanted) && !JDBC.equals(wanted)) {
      throw new IllegalStateException(
          "@ConditionalOnClewTaskStore value must be 'redis' or 'jdbc', but was '" + wanted + "'");
    }
    ConditionMessage.Builder message =
        ConditionMessage.forCondition(ConditionalOnClewTaskStore.class, wanted);
    String chosen = context.getEnvironment().getProperty(PROPERTY);
    if (StringUtils.hasText(chosen)) {
      return wanted.equals(chosen)
          ? ConditionOutcome.match(message.because(PROPERTY + " is " + chosen))
          : ConditionOutcome.noMatch(message.because(PROPERTY + " is " + chosen));
    }
    String other = REDIS.equals(wanted) ? JDBC : REDIS;
    if (ClewTaskStores.isPresent(other, context.getClassLoader())) {
      return ConditionOutcome.noMatch(
          message.because(PROPERTY + " is unset and clew-task-" + other + " is also present"));
    }
    return ConditionOutcome.match(
        message.because(PROPERTY + " is unset and clew-task-" + other + " is absent"));
  }
}
