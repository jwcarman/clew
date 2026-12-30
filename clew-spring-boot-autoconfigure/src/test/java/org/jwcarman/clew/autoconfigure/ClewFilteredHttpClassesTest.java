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

package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jwcarman.clew.autoconfigure.Received.asReceived;

import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.http.ClewHttpSettings;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.web.servlet.DispatcherServlet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * {@code clew-http} and Spring MVC are optional: the engine works without them. Here a filtering
 * class loader hides them from a classpath that has them; {@link ClewWithoutHttpTest} runs without
 * them on the classpath at all.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewFilteredHttpClassesTest {

  private static final AutoConfigurations CLEW =
      AutoConfigurations.of(ClewEngineAutoConfiguration.class, ClewHttpAutoConfiguration.class);

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** A tool bean. */
  public static class Greeter {
    @ClewTool(description = "Says hello")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }
  }

  private static final class NoSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // nothing is sent in these tests
    }

    @Override
    public void respond(JsonRpcResponse r) {
      // nothing is sent in these tests
    }
  }

  @Nested
  class Without_clew_http_or_spring_mvc {

    @Test
    void the_engine_starts_and_lists_tools() {
      ClewTestRunners.applicationContext()
          .withClassLoader(new FilteredClassLoader(ClewHttpSettings.class, DispatcherServlet.class))
          .withConfiguration(CLEW)
          .withBean(Greeter.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ClewHttpSettings.class);
            JsonNode listed =
                asReceived(
                        context
                            .getBean(MethodRegistry.class)
                            .find("tools/list")
                            .orElseThrow()
                            .handle(
                                JSON.readTree("{}"),
                                RequestContext.of(
                                    new RequestMeta(
                                        ProtocolVersion.CURRENT,
                                        JsonNodeFactory.instance.objectNode(),
                                        null)),
                                new NoSink()))
                    .get("tools");
            assertThat(listed).hasSize(1);
            assertThat(listed.get(0).get("name").asString()).isEqualTo("greet");
          });
    }
  }

  @Nested
  class With_spring_mvc_but_without_clew_http {

    @Test
    void a_servlet_application_starts_without_the_transport() {
      ClewTestRunners.webApplicationContext()
          .withClassLoader(
              new FilteredClassLoader(ClewHttpController.class, ClewHttpSettings.class))
          .withConfiguration(CLEW)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ClewHttpController.class);
            assertThat(context).doesNotHaveBean(ClewHttpSettings.class);
          });
    }
  }

  @Nested
  class Engine_side_classes {

    @ParameterizedTest
    @ValueSource(
        classes = {
          ClewEngineAutoConfiguration.class,
          ClewProperties.class,
          ClewProperties.Server.class,
          ClewProperties.Http.class,
          ClewHandlerScanner.class
        })
    void do_not_link_to_clew_http(Class<?> type) throws IOException {
      assertThat(refersToClewHttp(type)).as("%s refers to a clew-http type", type).isFalse();
    }

    @Test
    void the_http_auto_configuration_does() throws IOException {
      assertThat(refersToClewHttp(ClewHttpAutoConfiguration.class)).isTrue();
    }

    /**
     * Whether the class file names a {@code clew-http} type. Read as Latin-1, the constant pool
     * shows every type the class refers to by its internal name.
     */
    private static boolean refersToClewHttp(Class<?> type) throws IOException {
      String resource = type.getName().replace('.', '/') + ".class";
      try (InputStream in = type.getClassLoader().getResourceAsStream(resource)) {
        assertThat(in).as(resource).isNotNull();
        return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1)
            .contains("org/jwcarman/clew/http/");
      }
    }
  }
}
