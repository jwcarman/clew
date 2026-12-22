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
package org.jwcarman.clew.autoconfigure.observation;

import static io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.micrometer.common.KeyValues;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.GlobalObservationConvention;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.observe.DefaultClewRequestObservationConvention;
import org.jwcarman.clew.engine.observe.DefaultClewTaskObservationConvention;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.stdio.StdioSettings;
import org.jwcarman.clew.stdio.StdioTransport;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewObservationAutoConfigurationTest {

  private static final String DURATION = "mcp.server.operation.duration";

  private static final double[] SEMCONV_SECONDS = {
    0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 120, 300
  };

  private static final String META =
      "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\""
          + ProtocolVersion.CURRENT
          + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}";

  private static final String CALL =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"greet\","
          + "\"arguments\":{\"name\":\"obs\"},"
          + META
          + "}}\n";

  /** A tool to call. */
  public static class Greeter {
    @ClewTool(description = "Greet")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }
  }

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();

  /**
   * An application with the engine and one tool; its stdio transport is served by {@link
   * #serveStdin}.
   */
  private ApplicationContextRunner stdio(String input) {
    this.stdin = input;
    return ClewTestRunners.applicationContext()
        .withConfiguration(
            AutoConfigurations.of(
                ClewEngineAutoConfiguration.class, ClewMetricsAutoConfiguration.class))
        .withBean(Greeter.class);
  }

  private String stdin = "";

  /** Serves the input over a stdio transport on the context's own engine, until it ends. */
  private void serveStdin(AssertableApplicationContext context) {
    StdioTransport transport =
        new StdioTransport(
            context.getBean(ClewEngine.class),
            JsonRpcCodec.wireMapper(),
            new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
            out,
            new StdioSettings(1_000_000, Duration.ofSeconds(5)));
    transport.run();
    transport.close();
  }

  /** Boot's own registry auto-configuration and its meter registry, handler and filters. */
  private ApplicationContextRunner withBootMetrics(ApplicationContextRunner runner) {
    return runner
        .withConfiguration(
            AutoConfigurations.of(
                ObservationAutoConfiguration.class, MetricsAutoConfiguration.class))
        .withBean(SimpleMeterRegistry.class);
  }

  @Nested
  class TheRegistry {

    @Test
    void no_registry_means_noop() {
      stdio("")
          .run(context -> {
            assertThat(context).doesNotHaveBean(ObservationRegistry.class);
            assertThat(context.getBean(ClewObservations.class)).isEqualTo(ClewObservations.NOOP);
          });
    }

    @Test
    void two_observation_registries_fail_startup() {
      stdio("")
          .withBean("one", ObservationRegistry.class, TestObservationRegistry::create)
          .withBean("two", ObservationRegistry.class, TestObservationRegistry::create)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(NoUniqueBeanDefinitionException.class);
          });
    }

    @Test
    void two_clocks_fail_startup() {
      stdio("")
          .withBean("first", Clock.class, Clock::systemUTC)
          .withBean("second", Clock.class, Clock::systemUTC)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(NoUniqueBeanDefinitionException.class);
          });
    }

    @Test
    void a_registry_is_used_by_the_engine_over_stdio() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      stdio(CALL)
          .withBean(ObservationRegistry.class, () -> registry)
          .run(context -> {
            serveStdin(context);

            assertThat(context.getBean(ClewObservations.class).registry()).isSameAs(registry);
            assertThat(registry)
                .hasSingleObservationThat()
                .hasNameEqualTo(DURATION)
                .hasContextualNameEqualTo("tools/call greet")
                .hasLowCardinalityKeyValue("mcp.method.name", "tools/call")
                .hasLowCardinalityKeyValue("gen_ai.tool.name", "greet")
                .hasLowCardinalityKeyValue("network.transport", "pipe")
                .hasBeenStopped();
          });
    }

    @Test
    void the_property_reaches_clew_observations() {
      stdio("")
          .run(context ->
              assertThat(context.getBean(ClewObservations.class).recordClientAddress()).isFalse());
      stdio("")
          .withPropertyValues("clew.observability.record-client-address=true")
          .run(context ->
              assertThat(context.getBean(ClewObservations.class).recordClientAddress()).isTrue());
    }

    @Test
    void boots_registry_is_used_and_no_second_one_is_made() {
      stdio("")
          .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class))
          .run(context -> {
            assertThat(context).hasSingleBean(ObservationRegistry.class);
            assertThat(context.getBean(ClewObservations.class).registry())
                .isSameAs(context.getBean(ObservationRegistry.class));
            assertThat(context.getBean(ClewObservations.class).isNoop()).isTrue();
          });
    }

    @Test
    void a_handler_bean_on_boots_registry_sees_the_requests() {
      ObservationRecorder recorder = new ObservationRecorder();
      stdio(CALL)
          .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class))
          .withBean(ObservationHandler.class, () -> recorder)
          .run(context -> {
            serveStdin(context);

            assertThat(context.getBean(ClewObservations.class).isNoop()).isFalse();
            assertThat(recorder.names).containsExactly(DURATION);
          });
    }

    @Test
    void the_http_transport_is_observed_as_tcp() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  DispatcherServletAutoConfiguration.class,
                  WebMvcAutoConfiguration.class))
          .withPropertyValues("clew.encryption.active-key=" + "A".repeat(43) + "=")
          .withBean(Greeter.class)
          .withBean(ObservationRegistry.class, () -> registry)
          .run(context -> {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
            MvcResult result =
                mvc.perform(
                        post("/mcp")
                            .contentType(MediaType.APPLICATION_JSON)
                            .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
                            .header("Mcp-Method", "tools/call")
                            .header("Mcp-Name", "greet")
                            .content(CALL))
                    .andReturn();
            while (result.getRequest().isAsyncStarted()) {
              result.getAsyncResult(TimeUnit.SECONDS.toMillis(5));
              result = mvc.perform(asyncDispatch(result)).andReturn();
            }

            assertThat(registry)
                .hasSingleObservationThat()
                .hasNameEqualTo(DURATION)
                .hasLowCardinalityKeyValue("gen_ai.tool.name", "greet")
                .hasLowCardinalityKeyValue("network.transport", "tcp");
          });
    }
  }

  @Nested
  class Conventions {

    /** Adds a key to every request observation. */
    static class TenantConvention extends DefaultClewRequestObservationConvention
        implements GlobalObservationConvention<ClewRequestObservationContext> {
      @Override
      public KeyValues getLowCardinalityKeyValues(ClewRequestObservationContext context) {
        return super.getLowCardinalityKeyValues(context).and("app.tenant", "acme");
      }

      @Override
      public String getContextualName(ClewRequestObservationContext context) {
        return "mcp " + context.getMethod();
      }
    }

    /** Names every task round and step the same. */
    static class RenamingTaskConvention extends DefaultClewTaskObservationConvention
        implements GlobalObservationConvention<ClewTaskObservationContext> {
      RenamingTaskConvention() {
        super("app.task.work");
      }
    }

    @Test
    void a_global_convention_bean_replaces_the_default() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      stdio(CALL)
          .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class))
          .withBean(ObservationRegistry.class, () -> registry)
          .withBean(TenantConvention.class)
          .run(context -> {
            serveStdin(context);

            assertThat(registry)
                .hasSingleObservationThat()
                .hasNameEqualTo(DURATION)
                .hasContextualNameEqualTo("mcp tools/call")
                .hasLowCardinalityKeyValue("app.tenant", "acme")
                .hasLowCardinalityKeyValue("gen_ai.tool.name", "greet");
          });
    }

    @Test
    void a_global_task_convention_bean_names_the_rounds() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      stdio("")
          .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class))
          .withBean(ObservationRegistry.class, () -> registry)
          .withBean(RenamingTaskConvention.class)
          .run(context -> {
            observeRound(context.getBean(ClewObservations.class));

            assertThat(registry).hasSingleObservationThat().hasNameEqualTo("app.task.work");
          });
    }

    @Test
    void a_global_task_convention_on_the_registry_applies_to_rounds_and_steps() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      registry.observationConfig().observationConvention(new RenamingTaskConvention());
      stdio("")
          .withBean(ObservationRegistry.class, () -> registry)
          .run(context -> {
            observeRound(context.getBean(ClewObservations.class));

            assertThat(registry).hasSingleObservationThat().hasNameEqualTo("app.task.work");
          });
    }

    @Test
    void without_a_task_convention_the_names_are_the_defaults() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      stdio("")
          .withBean(ObservationRegistry.class, () -> registry)
          .run(context -> {
            observeRound(context.getBean(ClewObservations.class));

            assertThat(registry)
                .hasSingleObservationThat()
                .hasNameEqualTo("clew.task.round.duration")
                .doesNotHaveLowCardinalityKeyValueWithKey("clew.task.outcome");
          });
    }

    private static void observeRound(ClewObservations observations) {
      ClewTaskObservationContext round =
          new ClewTaskObservationContext(Kind.ROUND, null, null, null, null);
      observations.task(round).observe(() -> {});
    }
  }

  @Nested
  class BootsSwitches {

    /** Boot's registry, a handler that records every observation's name, and the properties. */
    private ApplicationContextRunner switched(ObservationRecorder recorder, String... properties) {
      return stdio(CALL)
          .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class))
          .withBean(ObservationHandler.class, () -> recorder)
          .withPropertyValues(properties);
    }

    /** Serves the call, then observes one round and one step outside any request. */
    private void observeAll(AssertableApplicationContext context) {
      serveStdin(context);
      ClewObservations observations = context.getBean(ClewObservations.class);
      observations
          .task(new ClewTaskObservationContext(Kind.ROUND, null, null, null, null))
          .observe(() -> {});
      observations.observeStep("step", () -> "done");
    }

    @Test
    void enable_clew_task_false_turns_off_rounds_only() {
      ObservationRecorder recorder = new ObservationRecorder();
      switched(recorder, "management.observations.enable.clew.task=false")
          .run(context -> {
            observeAll(context);

            assertThat(recorder.names).containsExactly(DURATION, "clew.step.duration");
          });
    }

    @Test
    void enable_clew_false_turns_off_rounds_and_steps_and_keeps_requests() {
      ObservationRecorder recorder = new ObservationRecorder();
      switched(recorder, "management.observations.enable.clew=false")
          .run(context -> {
            observeAll(context);

            assertThat(recorder.names).containsExactly(DURATION);
          });
    }

    @Test
    void enable_mcp_false_turns_off_requests_and_keeps_rounds_and_steps() {
      ObservationRecorder recorder = new ObservationRecorder();
      switched(recorder, "management.observations.enable.mcp=false")
          .run(context -> {
            observeAll(context);

            assertThat(recorder.names)
                .containsExactly("clew.task.round.duration", "clew.step.duration");
          });
    }

    @Test
    void a_predicate_bean_sees_the_names() {
      ObservationRecorder recorder = new ObservationRecorder();
      List<String> tested = new ArrayList<>();
      switched(recorder)
          .withBean(
              ObservationPredicate.class,
              () ->
                  (name, observed) -> {
                    tested.add(name);
                    return !"clew.step.duration".equals(name);
                  })
          .run(context -> {
            observeAll(context);

            assertThat(tested)
                .containsExactly(DURATION, "clew.task.round.duration", "clew.step.duration");
            assertThat(recorder.names).containsExactly(DURATION, "clew.task.round.duration");
          });
    }
  }

  @Nested
  class TheDurationHistogram {

    @Test
    void the_duration_histogram_has_the_advisory_buckets() {
      withBootMetrics(stdio(CALL))
          .run(context -> {
            serveStdin(context);

            Timer timer = context.getBean(SimpleMeterRegistry.class).find(DURATION).timer();
            assertThat(timer).isNotNull();
            assertThat(timer.getId().getBaseUnit()).isEqualTo("seconds");
            assertThat(timer.getId().getTag("gen_ai.tool.name")).isEqualTo("greet");
            assertThat(timer.count()).isEqualTo(1);
            assertThat(boundariesInSeconds(timer)).containsExactly(SEMCONV_SECONDS);
          });
    }

    @Test
    void the_slo_property_wins_over_the_advisory_buckets() {
      withBootMetrics(stdio(CALL))
          .withPropertyValues(
              "management.metrics.distribution.slo.mcp.server.operation.duration=1s,2s")
          .run(context -> {
            serveStdin(context);

            Timer timer = context.getBean(SimpleMeterRegistry.class).find(DURATION).timer();
            assertThat(timer).isNotNull();
            assertThat(boundariesInSeconds(timer)).containsExactly(1d, 2d);
          });
    }

    @Test
    void an_application_bucket_filter_wins() {
      withBootMetrics(stdio(CALL))
          .withBean(
              "clewOperationDurationBuckets",
              MeterFilter.class,
              () ->
                  new MeterFilter() {
                    @Override
                    public DistributionStatisticConfig configure(
                        Meter.Id id, DistributionStatisticConfig config) {
                      return DistributionStatisticConfig.builder()
                          .serviceLevelObjectives(1_000_000_000d, 2_000_000_000d)
                          .build()
                          .merge(config);
                    }
                  })
          .run(context -> {
            serveStdin(context);

            assertThat(context.getBeansOfType(MeterFilter.class))
                .containsOnlyKeys(
                    "clewOperationDurationBuckets", "clewMeterErrorTag", "propertiesMeterFilter");
            Timer timer = context.getBean(SimpleMeterRegistry.class).find(DURATION).timer();
            assertThat(timer).isNotNull();
            assertThat(boundariesInSeconds(timer)).containsExactly(1d, 2d);
          });
    }

    @Test
    void the_error_tag_is_dropped_from_clew_timers_on_boots_registry() {
      withBootMetrics(stdio(CALL))
          .run(context -> {
            serveStdin(context);

            Timer timer = context.getBean(SimpleMeterRegistry.class).find(DURATION).timer();
            assertThat(timer).isNotNull();
            assertThat(timer.getId().getTag("error")).isNull();
          });
    }

    @Test
    void other_meters_are_left_alone() {
      withBootMetrics(stdio(CALL))
          .run(context -> {
            MeterFilter filter = context.getBean("clewOperationDurationBuckets", MeterFilter.class);
            Meter.Id other = new Meter.Id("jvm.thing", Tags.empty(), null, null, Meter.Type.TIMER);
            DistributionStatisticConfig config = DistributionStatisticConfig.DEFAULT;

            assertThat(filter.configure(other, config)).isSameAs(config);
          });
    }

    @Test
    void without_micrometer_core_the_filter_backs_off() {
      stdio("")
          .withClassLoader(new FilteredClassLoader(MeterFilter.class))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("clewOperationDurationBuckets");
          });
    }

    private double[] boundariesInSeconds(Timer timer) {
      return Arrays.stream(timer.takeSnapshot().histogramCounts())
          .mapToDouble(count -> count.bucket(TimeUnit.SECONDS))
          .toArray();
    }
  }

  /** Remembers the name of every observation it sees. */
  static class ObservationRecorder implements ObservationHandler<Observation.Context> {
    final List<String> names = new ArrayList<>();

    @Override
    public boolean supportsContext(Observation.Context context) {
      return true;
    }

    @Override
    public void onStop(Observation.Context context) {
      names.add(context.getName());
    }
  }
}
