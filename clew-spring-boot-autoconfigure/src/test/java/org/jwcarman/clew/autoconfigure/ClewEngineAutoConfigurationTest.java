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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewExceptionTranslator;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.tool.ExceptionTranslators;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.model.ProtocolVersion;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewEngineAutoConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final RequestContext CTX = new RequestContext(ProtocolVersion.CURRENT, Map.of());
  private static final AtomicInteger ADVISED_CALLS = new AtomicInteger();

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** A tool bean. */
  public static class Greeter {
    @ClewTool(description = "Says hello")
    public String greet(String name) {
      return "Hello, " + name;
    }
  }

  /** Another bean that declares a tool of the same name as {@link Greeter}. */
  public static class OtherGreeter {
    @ClewTool(name = "greet")
    public String hello(String name) {
      return "Hi, " + name;
    }
  }

  /** The exception the translator tests throw. */
  static class Teapot extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  /** A tool that throws {@link Teapot}. */
  public static class Brewer {
    @ClewTool
    public String brew() {
      throw new Teapot();
    }
  }

  /** A service whose tool lives only on the implementation, behind an interface. */
  public interface Service {
    String run();
  }

  /** The implementation of {@link Service}. */
  public static class ServiceImpl implements Service {
    @Override
    @ClewTool
    public String run() {
      return "ran";
    }
  }

  /** A JDK proxy of a bean with no tools. */
  public interface Plain {
    String name();
  }

  @Configuration(proxyBeanMethods = false)
  static class TranslatorsInDeclarationOrder {
    @Bean
    Brewer brewer() {
      return new Brewer();
    }

    @Bean
    @Order(2)
    ClewExceptionTranslator<Teapot> lowPriority() {
      return ClewExceptionTranslator.of(Teapot.class, e -> ToolError.of("low"));
    }

    @Bean
    @Order(1)
    ClewExceptionTranslator<Teapot> highPriority() {
      return ClewExceptionTranslator.of(Teapot.class, e -> ToolError.of("high"));
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CglibProxiedGreeter {
    @Bean
    Greeter greeter() {
      ProxyFactory factory = new ProxyFactory(new Greeter());
      factory.setProxyTargetClass(true);
      MethodInterceptor counting =
          invocation -> {
            ADVISED_CALLS.incrementAndGet();
            return invocation.proceed();
          };
      factory.addAdvice(counting);
      return (Greeter) factory.getProxy();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class JdkProxiedService {
    @Bean
    Service service() {
      ProxyFactory factory = new ProxyFactory(new ServiceImpl());
      factory.setInterfaces(Service.class);
      return (Service) factory.getProxy();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class JdkProxiedPlain {
    @Bean
    Plain plain() {
      ProxyFactory factory = new ProxyFactory(new Object());
      factory.setInterfaces(Plain.class);
      factory.addAdvice((MethodInterceptor) invocation -> "plain");
      return (Plain) factory.getProxy();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomMapper {
    static final ToolResultMapper MAPPER = new ToolResultMapper(JSON);

    @Bean
    ToolResultMapper toolResultMapper() {
      return MAPPER;
    }
  }

  /** Discards notifications and responses: the handlers under test only return their result. */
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

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  private static JsonNode call(AssertableApplicationContext context, String method, String params) {
    return context
        .getBean(MethodRegistry.class)
        .find(method)
        .orElseThrow(() -> new AssertionError("No handler for " + method))
        .handle(JSON.readTree(params), CTX, new NoSink());
  }

  private static JsonNode callTool(
      AssertableApplicationContext context, String name, String arguments) {
    return call(
        context, "tools/call", "{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}");
  }

  private static JsonNode serverInfo(AssertableApplicationContext context) {
    return call(context, "server/discover", "{}")
        .get("_meta")
        .get("io.modelcontextprotocol/serverInfo");
  }

  @BeforeEach
  void reset_counters() {
    ADVISED_CALLS.set(0);
  }

  @Nested
  class Defaults {

    @Test
    void engine_present_with_defaults() {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(context).hasSingleBean(JsonRpcCodec.class);
        assertThat(context).hasSingleBean(MethodRegistry.class);
        assertThat(context).hasSingleBean(ToolRegistry.class);
        assertThat(context).hasSingleBean(ToolSchemaGenerator.class);
        assertThat(context).hasSingleBean(ToolResultMapper.class);
        assertThat(context).hasSingleBean(ExceptionTranslators.class);
        assertThat(context).hasSingleBean(ClewEngine.class);
        MethodRegistry methods = context.getBean(MethodRegistry.class);
        assertThat(methods.find("server/discover")).isPresent();
        assertThat(methods.find("tools/list")).isPresent();
        assertThat(methods.find("tools/call")).isPresent();
      });
    }

    @Test
    void server_identity_defaults_to_clew_server_and_zero_version() {
      runner.run(context -> {
        JsonNode info = serverInfo(context);
        assertThat(info.get("name").asString()).isEqualTo("clew-server");
        assertThat(info.get("version").asString()).isEqualTo("0.0.0");
      });
    }

    @Test
    void server_name_falls_back_to_the_spring_application_name() {
      runner
          .withPropertyValues("spring.application.name=orders")
          .run(context ->
              assertThat(serverInfo(context).get("name").asString()).isEqualTo("orders"));
    }

    @Test
    void configured_identity_wins_over_the_application_name() {
      runner
          .withPropertyValues(
              "spring.application.name=orders",
              "clew.server.name=y",
              "clew.server.version=2.1.0",
              "clew.server.title=Why")
          .run(context -> {
            JsonNode info = serverInfo(context);
            assertThat(info.get("name").asString()).isEqualTo("y");
            assertThat(info.get("version").asString()).isEqualTo("2.1.0");
            assertThat(info.get("title").asString()).isEqualTo("Why");
          });
    }

    @Test
    void startup_with_a_tool_logs_nothing_at_warn_or_above() {
      Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      logs.start();
      root.addAppender(logs);
      try {
        runner.withBean(Greeter.class).run(context -> assertThat(context).hasNotFailed());
      } finally {
        root.detachAppender(logs);
        logs.stop();
      }

      assertThat(logs.list).noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
    }

    @Test
    void no_tools_means_no_tools_capability() {
      runner.run(context ->
          assertThat(call(context, "server/discover", "{}").get("capabilities").has("tools"))
              .isFalse());
    }
  }

  @Nested
  class Scanning {

    @Test
    void discovers_clew_tool_beans() {
      runner
          .withBean(Greeter.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ToolRegistry.class).find("greet")).isPresent();

            JsonNode listed = call(context, "tools/list", "{}").get("tools");
            assertThat(listed).hasSize(1);
            assertThat(listed.get(0).get("name").asString()).isEqualTo("greet");

            JsonNode result = callTool(context, "greet", "{\"name\":\"Ada\"}");
            assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("Hello, Ada");
          });
    }

    @Test
    void discover_advertises_the_tools_capability_once_tools_are_scanned() {
      runner
          .withBean(Greeter.class)
          .run(context ->
              assertThat(call(context, "server/discover", "{}").get("capabilities").has("tools"))
                  .isTrue());
    }

    @Test
    void duplicate_tool_name_fails_startup_naming_both_beans() {
      runner
          .withBean("first", Greeter.class)
          .withBean("second", OtherGreeter.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("greet")
                .contains("first")
                .contains("second")
                .contains("Greeter.greet")
                .contains("OtherGreeter.hello");
          });
    }
  }

  @Nested
  class Overriding {

    @Test
    void user_bean_overrides_default() {
      runner
          .withUserConfiguration(CustomMapper.class)
          .run(context -> {
            assertThat(context).hasSingleBean(ToolResultMapper.class);
            assertThat(context.getBean(ToolResultMapper.class)).isSameAs(CustomMapper.MAPPER);
          });
    }

    @Test
    void the_application_object_mapper_is_not_used_and_not_replaced() {
      JsonMapper applicationMapper = JsonMapper.builder().build();
      runner
          .withBean(JsonMapper.class, () -> applicationMapper)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).getBeans(JsonMapper.class).hasSize(1);
            assertThat(context.getBean(JsonMapper.class)).isSameAs(applicationMapper);
          });
    }
  }

  @Nested
  class Translators {

    @Test
    void the_higher_priority_translator_wins_end_to_end() {
      runner
          .withUserConfiguration(TranslatorsInDeclarationOrder.class)
          .run(context -> {
            JsonNode result = callTool(context, "brew", "{}");
            assertThat(result.get("isError").asBoolean()).isTrue();
            assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("high");
          });
    }
  }

  @Nested
  class Proxies {

    @Test
    void a_cglib_proxied_bean_registers_and_runs_through_its_advice() {
      runner
          .withUserConfiguration(CglibProxiedGreeter.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode result = callTool(context, "greet", "{\"name\":\"Ada\"}");
            assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("Hello, Ada");
            assertThat(ADVISED_CALLS).hasValue(1);
          });
    }

    @Test
    void a_jdk_proxy_hiding_tool_methods_fails_startup_asking_for_class_based_proxies() {
      runner
          .withUserConfiguration(JdkProxiedService.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("service")
                .contains("ServiceImpl")
                .contains("class-based");
          });
    }

    @Test
    void a_jdk_proxy_of_a_bean_without_tools_is_fine() {
      runner
          .withUserConfiguration(JdkProxiedPlain.class)
          .run(context -> assertThat(context).hasNotFailed());
    }
  }
}
