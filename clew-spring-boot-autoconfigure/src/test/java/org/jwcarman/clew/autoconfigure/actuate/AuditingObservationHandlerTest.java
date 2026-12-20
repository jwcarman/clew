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
package org.jwcarman.clew.autoconfigure.actuate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.api.ClewResourceTemplate;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.autoconfigure.ClewActuatorAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.security.ClewMethodSecurityAutoConfiguration;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext.Subject;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.actuate.autoconfigure.audit.AuditAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.access.prepost.PreAuthorize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The audit events of real requests: the engine, Boot's own observation registry and audit
 * listener, and an in-memory audit repository, as an application has them.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AuditingObservationHandlerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String DURATION = "mcp.server.operation.duration";
  private static final String LOGIN = "{\"name\":\"login\",\"arguments\":{\"password\":\"x\"}}";
  private static final String ISSUER = "https://issuer.example.com";
  private static final ClewIdentity ALICE = new ClewIdentity(ISSUER, "alice", Map.of());
  private static final String PLAIN = "{}";

  /** Tools, a prompt and resources to call. */
  public static class Handlers {
    @ClewTool(description = "Login")
    public String login(@Schema(description = "The password") String password) {
      return "welcome";
    }

    @ClewTool(description = "Refuse")
    public String refuse() {
      throw new ClewToolException("not today");
    }

    @ClewTool(description = "Broken")
    public String broken() {
      throw new ClewProtocolException(ProtocolError.of(-32050, "Broken"));
    }

    /** Stops as a cancelled call does: its work was interrupted. */
    @ClewTool(description = "Cancelled")
    public String cancelled() {
      throw new IllegalStateException(new InterruptedException("cancelled"));
    }

    /** Fails as a call whose client went away does: the transport interrupted its thread. */
    @ClewTool(description = "Abandoned")
    public String abandoned() {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("The connection is gone");
    }

    @ClewTool(description = "Overflow")
    public String overflow() {
      throw new StackOverflowError("deep");
    }

    @ClewPrompt(description = "Greeting")
    public String greeting(@Schema(description = "The name") String name) {
      return "Hello " + name;
    }

    @ClewResource(uri = "config://app", description = "Config")
    public String config() {
      return "{}";
    }

    @ClewResourceTemplate(uriTemplate = "files://{+path}", description = "File")
    public String file(@Schema(description = "The path") String path) {
      return path;
    }
  }

  /** A tool and a resource that only an admin may see. */
  public static class Guarded {
    @ClewTool(description = "Purge")
    @PreAuthorize("hasRole('ADMIN')")
    public String purge() {
      return "purged";
    }

    /** Guarded, with nothing to fall back to: a refused read. */
    @ClewResourceTemplate(uriTemplate = "vault://{id}", description = "Vault")
    @PreAuthorize("hasRole('ADMIN')")
    public String vault(@Schema(description = "The id") String id) {
      return "vault " + id;
    }

    /** Overlaps {@code files://{+path}}, which serves this URI to anyone else. */
    @ClewResource(uri = "files://admin/notes", description = "Notes")
    @PreAuthorize("hasRole('ADMIN')")
    public String notes() {
      return "admin notes";
    }
  }

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ObservationAutoConfiguration.class,
                  AuditAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class,
                  ClewActuatorAutoConfiguration.class))
          .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
          .withBean(Handlers.class);

  @Nested
  class Calls {

    @Test
    void a_call_is_audited_without_its_arguments() {
      runner.run(context -> {
        JsonRpcResponse response =
            send(
                context,
                ALICE,
                PLAIN,
                "tools/call",
                "{\"name\":\"login\",\"arguments\":{\"password\":\"hunter2\"}}");
        assertThat(response).isInstanceOf(JsonRpcResult.class);

        AuditEvent event = single(context, ClewAuditEvents.TOOL_CALL);
        assertThat(event.getPrincipal()).isEqualTo("alice");
        assertThat(event.getData())
            .containsOnly(
                Map.entry("name", "login"),
                Map.entry("outcome", "success"),
                Map.entry("issuer", ISSUER));
        assertThat(event.toString()).doesNotContain("hunter2", "password");
        assertThat(events(context)).hasSize(1);
      });
    }

    @Test
    void a_tool_error_is_outcome_tool_error() {
      runner.run(context -> {
        send(context, ALICE, PLAIN, "tools/call", "{\"name\":\"refuse\"}");

        AuditEvent event = single(context, ClewAuditEvents.TOOL_CALL);
        assertThat(event.getData())
            .containsEntry("name", "refuse")
            .containsEntry("outcome", "tool_error")
            .doesNotContainKey("code");
        assertThat(event.toString()).doesNotContain("not today");
      });
    }

    @Test
    void a_json_rpc_error_records_its_code() {
      runner.run(context -> {
        send(context, ALICE, PLAIN, "tools/call", "{\"name\":\"broken\"}");

        AuditEvent event = single(context, ClewAuditEvents.TOOL_CALL);
        assertThat(event.getData())
            .containsEntry("name", "broken")
            .containsEntry("outcome", "error")
            .containsEntry("code", -32050);
        assertThat(event.toString()).doesNotContain("Broken");
      });
    }

    @Test
    void a_cancelled_call_is_incomplete() {
      runner.run(context -> {
        Responses cancelled = new Responses();
        cancelled.cancelRequested = true;

        assertThat(sendUnanswered(context, ALICE, cancelled, "cancelled")).isEmpty();

        assertThat(single(context, ClewAuditEvents.TOOL_CALL).getData())
            .containsEntry("name", "cancelled")
            .containsEntry("outcome", "incomplete")
            .doesNotContainKey("code");
      });
    }

    @Test
    void a_call_whose_client_went_away_is_incomplete() {
      runner.run(context -> {
        Responses disconnected = new Responses();
        disconnected.cancelRequested = true;

        assertThat(sendUnanswered(context, ALICE, disconnected, "abandoned")).isEmpty();

        assertThat(single(context, ClewAuditEvents.TOOL_CALL).getData())
            .containsEntry("name", "abandoned")
            .containsEntry("outcome", "incomplete");
      });
    }

    @Test
    void a_virtual_machine_error_is_audited_as_the_internal_error_it_was_answered_with() {
      runner.run(context -> {
        assertThatThrownBy(
                () -> send(context, ALICE, PLAIN, "tools/call", "{\"name\":\"overflow\"}"))
            .isInstanceOf(StackOverflowError.class);

        assertThat(single(context, ClewAuditEvents.TOOL_CALL).getData())
            .containsEntry("name", "overflow")
            .containsEntry("outcome", "error")
            .containsEntry("code", -32603);
      });
    }

    @Test
    void prompts_and_resources_have_their_own_types() {
      runner.run(context -> {
        send(
            context,
            ALICE,
            PLAIN,
            "prompts/get",
            "{\"name\":\"greeting\",\"arguments\":{\"name\":\"Ada\"}}");
        send(context, ALICE, PLAIN, "resources/read", "{\"uri\":\"config://app\"}");
        send(context, ALICE, PLAIN, "resources/read", "{\"uri\":\"files://private/diary.txt\"}");

        assertThat(single(context, ClewAuditEvents.PROMPT_GET).getData())
            .containsEntry("name", "greeting")
            .containsEntry("outcome", "success");
        assertThat(events(context, ClewAuditEvents.RESOURCE_READ))
            .extracting(event -> event.getData().get("name"))
            .containsExactly("config://app", "files://{+path}");
        assertThat(events(context).toString()).doesNotContain("Ada", "diary");
      });
    }

    @Test
    void an_unregistered_name_is_not_audited() {
      runner.run(context -> {
        send(context, ALICE, PLAIN, "tools/call", "{\"name\":\"no_such_tool_x\"}");
        send(context, ALICE, PLAIN, "prompts/get", "{\"name\":\"no_such_prompt\"}");
        send(context, ALICE, PLAIN, "resources/read", "{\"uri\":\"nowhere://x\"}");
        send(context, ALICE, PLAIN, "tools/list", "{}");

        assertThat(events(context)).isEmpty();
      });
    }

    @Test
    void anonymous_is_anonymous_user() {
      runner.run(context -> {
        send(context, ClewIdentity.ANONYMOUS, PLAIN, "tools/call", "{\"name\":\"refuse\"}");

        AuditEvent event = single(context, ClewAuditEvents.TOOL_CALL);
        assertThat(event.getPrincipal()).isEqualTo("anonymousUser");
        assertThat(event.getData()).doesNotContainKey("issuer");
      });
    }

    @Test
    void an_identity_without_an_issuer_has_no_issuer() {
      runner.run(context -> {
        send(
            context,
            new ClewIdentity(null, "bob", Map.of()),
            PLAIN,
            "tools/call",
            "{\"name\":\"refuse\"}");

        AuditEvent event = single(context, ClewAuditEvents.TOOL_CALL);
        assertThat(event.getPrincipal()).isEqualTo("bob");
        assertThat(event.getData()).doesNotContainKey("issuer");
      });
    }
  }

  @Nested
  class Refusals {

    private final ApplicationContextRunner secured =
        runner
            .withConfiguration(AutoConfigurations.of(ClewMethodSecurityAutoConfiguration.class))
            .withBean(Guarded.class);

    @Test
    void a_refused_call_is_audited_as_an_error_with_its_registered_name() {
      secured.run(context -> {
        JsonRpcResponse response =
            send(context, ALICE, PLAIN, "tools/call", "{\"name\":\"purge\"}");
        assertThat(response).isInstanceOf(JsonRpcError.class);

        AuditEvent event = single(context, ClewAuditEvents.TOOL_CALL);
        assertThat(event.getPrincipal()).isEqualTo("alice");
        assertThat(event.getData())
            .containsEntry("name", "purge")
            .containsEntry("outcome", "error")
            .containsEntry("code", -32602);
      });
    }

    @Test
    void a_refused_read_is_audited_as_an_error_naming_the_refused_entry() {
      secured.run(context -> {
        JsonRpcResponse response =
            send(context, ALICE, PLAIN, "resources/read", "{\"uri\":\"vault://42\"}");
        assertThat(response).isInstanceOf(JsonRpcError.class);
        assertThat(response.toString()).doesNotContain("vault://{id}");

        AuditEvent event = single(context, ClewAuditEvents.RESOURCE_READ);
        assertThat(event.getData())
            .containsEntry("name", "vault://{id}")
            .containsEntry("outcome", "error")
            .containsKey("code");
        assertThat(event.getData().values()).doesNotContain("vault://42");
      });
    }

    @Test
    void a_read_names_the_entry_that_served_it_not_a_hidden_one() {
      secured.run(context -> {
        JsonNode read =
            result(
                send(context, ALICE, PLAIN, "resources/read", "{\"uri\":\"files://admin/notes\"}"));
        assertThat(read.toString()).doesNotContain("admin notes");

        assertThat(single(context, ClewAuditEvents.RESOURCE_READ).getData())
            .containsEntry("name", "files://{+path}")
            .containsEntry("outcome", "success");
      });
    }
  }

  @Nested
  class Switches {

    @Test
    void turning_off_the_request_observation_turns_off_the_call_audit() {
      runner
          .withPropertyValues("management.observations.enable.mcp=false")
          .run(context -> {
            send(context, ALICE, PLAIN, "tools/call", LOGIN);

            assertThat(events(context)).isEmpty();
          });
    }

    @Test
    void denying_the_meter_drops_only_the_meter() {
      ApplicationContextRunner metered =
          runner
              .withConfiguration(AutoConfigurations.of(MetricsAutoConfiguration.class))
              .withBean(SimpleMeterRegistry.class);
      metered.run(context -> {
        send(context, ALICE, PLAIN, "tools/call", LOGIN);

        assertThat(context.getBean(SimpleMeterRegistry.class).find(DURATION).timer()).isNotNull();
      });
      metered
          .withPropertyValues("management.metrics.enable." + DURATION + "=false")
          .run(context -> {
            send(context, ALICE, PLAIN, "tools/call", LOGIN);

            assertThat(context.getBean(SimpleMeterRegistry.class).find(DURATION).timer()).isNull();
            assertThat(single(context, ClewAuditEvents.TOOL_CALL).getData())
                .containsEntry("outcome", "success");
          });
    }
  }

  /** The handler on its own, given the contexts the engine makes. */
  @Nested
  class Contexts {

    private final List<Object> published = new ArrayList<>();
    private final AuditingObservationHandler handler =
        new AuditingObservationHandler(published::add);

    @Test
    void only_request_contexts_are_supported() {
      assertThat(handler.supportsContext(new Observation.Context())).isFalse();
      assertThat(handler.supportsContext(request(new Subject("tools/call", null)))).isTrue();
      assertThat(
              handler.supportsContext(
                  new ClewTaskObservationContext(Kind.ROUND, "job", "abc123", ALICE, null)))
          .isFalse();
    }

    @Test
    void a_request_for_an_unregistered_method_is_not_audited() {
      ClewRequestObservationContext request = request(new Subject(null, null));
      request.setTarget("login");

      handler.onStop(request);

      assertThat(published).isEmpty();
    }

    private static ClewRequestObservationContext request(Subject subject) {
      return new ClewRequestObservationContext(
          null, subject, "1", null, ALICE, ClewRequestObservationContext.TCP);
    }
  }

  // ------------------------------------------------------------------------------------------

  /** Sends one request as {@code identity} and returns its one response. */
  private static JsonRpcResponse send(
      AssertableApplicationContext context,
      ClewIdentity identity,
      String capabilities,
      String method,
      String params) {
    RequestContext ctx =
        RequestContext.of(
                new RequestMeta(
                    ProtocolVersion.CURRENT, (ObjectNode) JSON.readTree(capabilities), null))
            .withIdentity(identity);
    Responses sink = new Responses();
    context
        .getBean(ClewEngine.class)
        .handle(
            new JsonRpcRequest(JSON.getNodeFactory().numberNode(1), method, JSON.readTree(params)),
            ctx,
            sink);
    assertThat(sink.responses).hasSize(1);
    return sink.responses.getFirst();
  }

  /**
   * Calls the tool {@code name}, which the engine leaves unanswered because {@code sink} reports
   * its transport's cancel, and returns what was sent; clears the interrupt the engine re-asserts
   * on this thread.
   */
  private static List<JsonRpcResponse> sendUnanswered(
      AssertableApplicationContext context, ClewIdentity identity, Responses sink, String name) {
    RequestContext ctx =
        RequestContext.of(
                new RequestMeta(ProtocolVersion.CURRENT, (ObjectNode) JSON.readTree(PLAIN), null))
            .withIdentity(identity);
    try {
      context
          .getBean(ClewEngine.class)
          .handle(
              new JsonRpcRequest(
                  JSON.getNodeFactory().numberNode(1),
                  "tools/call",
                  JSON.readTree("{\"name\":\"" + name + "\"}")),
              ctx,
              sink);
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
    return sink.responses;
  }

  private static JsonNode result(JsonRpcResponse response) {
    assertThat(response).isInstanceOf(JsonRpcResult.class);
    return ((JsonRpcResult) response).result();
  }

  private static List<AuditEvent> events(AssertableApplicationContext context) {
    return context.getBean(AuditEventRepository.class).find(null, null, null);
  }

  private static List<AuditEvent> events(AssertableApplicationContext context, String type) {
    return context.getBean(AuditEventRepository.class).find(null, null, type);
  }

  private static AuditEvent single(AssertableApplicationContext context, String type) {
    List<AuditEvent> found = events(context, type);
    assertThat(found).as(events(context).toString()).hasSize(1);
    return found.getFirst();
  }

  /** Collects the responses. */
  private static final class Responses implements ResponseSink {
    private final List<JsonRpcResponse> responses = new ArrayList<>();
    private boolean cancelRequested;

    @Override
    public boolean cancelRequested() {
      return cancelRequested;
    }

    @Override
    public void notify(JsonRpcNotification n) {
      // no notifications are expected
    }

    @Override
    public void respond(JsonRpcResponse r) {
      responses.add(r);
    }
  }
}
