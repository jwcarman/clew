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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.specular.TypeRef;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NativeImageTest {

  /**
   * Fails on a type with nothing to write, so a JVM test sees the {@link
   * InvalidDefinitionException} that a native image without a type's hints gives.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(SerializationFeature.FAIL_ON_EMPTY_BEANS).build();

  /** A type Jackson finds nothing to write in, as a native image without its hints sees one. */
  static final class Hidden {
    @Override
    public String toString() {
      return "hidden";
    }
  }

  private final ToolResultMapper tools = new ToolResultMapper(JSON);
  private final HandlerFailures failures =
      new HandlerFailures(new ExceptionTranslators(List.of()), JSON, JSON);
  private final Logger failuresLogger = (Logger) LoggerFactory.getLogger(HandlerFailures.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private boolean originalAdditive;

  @BeforeEach
  void capture_failure_logs() {
    originalAdditive = failuresLogger.isAdditive();
    failuresLogger.setAdditive(false);
    logs.start();
    failuresLogger.addAppender(logs);
  }

  @AfterEach
  void release_failure_logs() {
    failuresLogger.detachAppender(logs);
    failuresLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private Throwable loggedFailure() {
    ILoggingEvent warning =
        logs.list.stream().filter(e -> e.getLevel() == Level.WARN).findFirst().orElseThrow();
    return ((ThrowableProxy) warning.getThrowableProxy()).getThrowable();
  }

  @Nested
  class In_an_image {

    @Test
    void a_missing_binding_hint_names_the_type() {
      ToolError error = ToolError.of("failed").withDetails(new Hidden());
      ProtocolError protocol = ProtocolError.of(-32001, "failed").withData(new Hidden());
      System.setProperty(NativeImage.IMAGE_CODE, "runtime");
      try {
        assertThat(NativeImage.inImage()).isTrue();
        assertThatThrownBy(() -> tools.error(error))
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(InvalidDefinitionException.class)
            .hasMessageContaining(Hidden.class.getName() + " cannot be bound")
            .hasMessageContaining(
                "@RegisterReflectionForBinding(" + Hidden.class.getCanonicalName() + ".class)");

        JsonRpcException wire = failures.fromProtocolError("tool 'fails'", protocol);

        assertThat(wire).isInstanceOf(JsonRpcException.InternalError.class);
        assertThat(loggedFailure())
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(InvalidDefinitionException.class)
            .hasMessageContaining(
                "@RegisterReflectionForBinding(" + Hidden.class.getCanonicalName() + ".class)");
      } finally {
        System.clearProperty(NativeImage.IMAGE_CODE);
      }
    }

    @Test
    void a_generic_type_is_named_whole() {
      IllegalStateException error =
          NativeImage.missingBinding(new TypeRef<List<Hidden>>() {}.type(), null);

      assertThat(error)
          .hasMessageStartingWith("java.util.List<" + Hidden.class.getName() + "> cannot be bound")
          .hasMessageContaining("@RegisterReflectionForBinding naming each class in it")
          .hasNoCause();
    }
  }

  @Nested
  class Outside_an_image {

    @Test
    void off_image_errors_are_unchanged() {
      ToolError error = ToolError.of("failed").withDetails(new Hidden());
      ProtocolError protocol = ProtocolError.of(-32001, "failed").withData(new Hidden());

      assertThat(NativeImage.inImage()).isFalse();
      assertThatThrownBy(() -> tools.error(error))
          .isExactlyInstanceOf(InvalidDefinitionException.class);

      failures.fromProtocolError("tool 'fails'", protocol);

      assertThat(loggedFailure()).isExactlyInstanceOf(InvalidDefinitionException.class);
    }
  }
}
