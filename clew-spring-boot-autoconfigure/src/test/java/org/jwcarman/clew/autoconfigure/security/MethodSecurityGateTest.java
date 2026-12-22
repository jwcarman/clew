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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.lang.reflect.Method;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.ReflectionUtils;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MethodSecurityGateTest {

  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);

  /** What the failing expression carries; it must never reach a log. */
  private static final String SECRET = "s3cret-token";

  private final Logger logger = (Logger) LoggerFactory.getLogger(MethodSecurityGate.class);

  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  private AnnotationConfigApplicationContext context;

  private boolean additive;

  /** A bean whose check fails rather than decides. */
  public static class Policy {
    public boolean explode() {
      throw new IllegalStateException("lookup failed for " + SECRET);
    }
  }

  public static class Handlers {
    @PreAuthorize("@policy.explode()")
    public String fragile() {
      return "fragile";
    }
  }

  /** The policy bean, and the method-security proxy startup requires for the annotation. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(proxyTargetClass = true)
  static class Beans {
    @Bean
    Policy policy() {
      return new Policy();
    }
  }

  @BeforeEach
  void captureLogs() {
    additive = logger.isAdditive();
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
    context = new AnnotationConfigApplicationContext(Beans.class, Handlers.class);
  }

  @AfterEach
  void tearDown() {
    logger.detachAppender(logs);
    logger.setAdditive(additive);
    logs.stop();
    context.close();
    SecurityContextHolder.clearContext();
  }

  private HandlerGate fragileGate() {
    Method fragile = ReflectionUtils.findMethod(Handlers.class, "fragile");
    HandlerMethod handler =
        HandlerMethod.of(fragile, Handlers.class, "Tool method", HandlerKind.TOOL);
    return new MethodSecurityHandlerAccess(context, new PlainIdentityAuthentications())
        .gate(handler, context.getBean(Handlers.class));
  }

  @Nested
  class When_the_expression_throws {

    @Test
    void a_list_hides_an_entry_whose_expression_throws_and_warns() {
      HandlerGate gate = fragileGate();

      assertThat(gate.permits(ALICE)).isFalse();
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.WARN)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains(Handlers.class.getName() + ".fragile");
            assertThat(event.getFormattedMessage()).doesNotContain(SECRET);
            assertThat(event.getThrowableProxy()).isNull();
          });
    }

    @Test
    void a_call_whose_expression_throws_still_errors() {
      HandlerGate gate = fragileGate();

      assertThatThrownBy(() -> gate.admits(ALICE)).isInstanceOf(RuntimeException.class);
    }
  }
}
