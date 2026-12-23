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

import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Function;
import org.jwcarman.clew.api.prompt.ClewPromptTemplates;
import org.jwcarman.clew.engine.apps.ViewUris;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.EventStreams;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.StaticResource;
import org.jwcarman.clew.engine.skill.SkillCatalog;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.util.ClassUtils;

/**
 * Logs a one-shot summary of the server at INFO once the application has started: the clew version,
 * the MCP version and the transport on a header line, then the primitives that were registered,
 * with their names when there are few, the views by path ({@code apps}), the skills by path ({@code
 * skills}), the number of events with their store ({@code events}) and the task tools if there are
 * any, and how the encryption key is set. It is one log call, so lines from other threads cannot
 * interleave with it.
 *
 * <p>Rows for the pluggable pieces follow: the {@code task store} (only with task tools: the
 * store's class, marked not durable for the in-memory default), the {@code identity} resolver (only
 * over HTTP: the OAuth2 resource server, the Spring Security principal, anonymous without Spring
 * Security, or the application's own resolver), and {@code observation}, which is {@code on} only
 * when an {@link ObservationRegistry} with handlers is in play, since Micrometer creates no
 * observation otherwise. A row for the {@code prompt engine}, the {@code tool registry}, the {@code
 * translators} or the {@code converter} appears only when the application has replaced clew's own
 * bean, and names the replacement's class.
 *
 * <p>It listens for {@link ApplicationStartedEvent}, which every {@code SpringApplication}
 * publishes, with or without a web server, and ignores the event of another context, such as a
 * child's. That event comes before the application runners, so the banner also shows for the stdio
 * transport, whose runner serves standard input until it ends and then closes the context, so that
 * no ready event ever follows. It never prints a key, a key ID or any other secret.
 */
final class ClewStartupBanner implements ApplicationListener<ApplicationStartedEvent> {

  /**
   * clew's own build-info, beside this class in its jar: the {@code build-info} goal of {@code
   * spring-boot-maven-plugin} writes it there, apart from the application's {@code
   * META-INF/build-info.properties}. {@code ClewRuntimeHints} keeps it in a native image.
   */
  static final String BUILD_INFO = "build-info.properties";

  /** Shown when the build-info is missing: clew compiled by an IDE that skipped the goal. */
  private static final String DEV_VERSION = "dev";

  /** clew's version, from its build-info. */
  static final String CLEW_VERSION = version(ClewStartupBanner.class.getResource(BUILD_INFO));

  private static final Logger LOG = LoggerFactory.getLogger(ClewStartupBanner.class);

  /** The most names of one primitive the banner lists; more than this shows the count only. */
  private static final int MAX_NAMES = 10;

  /** The bean names clew's own overridable beans have; another name means the user's. */
  private static final String CLEW_PROMPT_TEMPLATES = "clewPromptTemplates";

  private static final String CLEW_TOOL_REGISTRY = "clewToolRegistry";
  private static final String CLEW_EXCEPTION_TRANSLATORS = "clewExceptionTranslators";
  private static final String CLEW_STRING_CONVERTER = "clewStringConverter";

  /** The filter chain bean that {@code @EnableWebSecurity} defines. */
  private static final String SPRING_SECURITY_FILTER_CHAIN = "springSecurityFilterChain";

  private final ToolRegistry tools;
  private final PromptRegistry prompts;
  private final ResourceRegistry resources;
  private final CompletionRegistry completions;
  private final EncryptionKeys encryptionKeys;
  private final String transport;
  private final ApplicationContext context;

  ClewStartupBanner(
      ToolRegistry tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions,
      EncryptionKeys encryptionKeys,
      String transport,
      ApplicationContext context) {
    this.tools = tools;
    this.prompts = prompts;
    this.resources = resources;
    this.completions = completions;
    this.encryptionKeys = encryptionKeys;
    this.transport = transport;
    this.context = context;
  }

  @Override
  public void onApplicationEvent(ApplicationStartedEvent event) {
    if (event.getApplicationContext() == context && LOG.isInfoEnabled()) {
      LOG.info("{}", banner());
    }
  }

  /**
   * One row of the table under the header: a label with a count and the names, if any, or a label
   * with a text in place of the count.
   */
  private record Row(String label, int count, List<String> names, String text) {

    Row(String label, int count, List<String> names) {
      this(label, count, names, null);
    }

    static Row text(String label, String text) {
      return new Row(label, 0, List.of(), text);
    }

    boolean counted() {
      return text == null;
    }
  }

  private String banner() {
    List<Row> rows = new ArrayList<>();
    rows.add(row("tools", tools.all(), tool -> tool.signature().name()));
    rows.add(row("prompts", prompts.all(), prompt -> prompt.signature().name()));
    rows.add(row("resources", resources.resources(), r -> r.signature().name()));
    rows.add(row("templates", resources.templates(), t -> t.signature().name()));
    List<String> views = views();
    if (!views.isEmpty()) {
      rows.add(row("apps", views, path -> path));
    }
    List<String> skills =
        context.getBeanProvider(SkillCatalog.class).getIfAvailable(SkillCatalog::none).paths();
    if (!skills.isEmpty()) {
      rows.add(row("skills", skills, path -> path));
    }
    EventCatalog events = context.getBeanProvider(EventCatalog.class).getIfAvailable();
    if (events != null && !events.isEmpty()) {
      rows.add(Row.text("events", events(events)));
    }
    rows.add(row("completions", completions.all(), c -> completionName(c.signature())));
    List<RegisteredTool> taskTools =
        tools.all().stream().filter(tool -> tool.taskOptions().isPresent()).toList();
    if (!taskTools.isEmpty()) {
      rows.add(row("tasks", taskTools, tool -> tool.signature().name()));
      rows.add(Row.text("task store", taskStore()));
    }
    rows.add(Row.text("encryption", encryption()));
    if (context.containsBeanDefinition(ClewEngineAutoConfiguration.HTTP_CONTROLLER_BEAN)) {
      rows.add(Row.text("identity", HttpIdentity.describe(context)));
    }
    rows.add(Row.text("observation", observation()));
    replaced(rows, "prompt engine", ClewPromptTemplates.class, CLEW_PROMPT_TEMPLATES);
    replaced(rows, "tool registry", ToolRegistry.class, CLEW_TOOL_REGISTRY);
    replaced(rows, "translators", ExceptionTranslators.class, CLEW_EXCEPTION_TRANSLATORS);
    replaced(rows, "converter", StringConverter.class, CLEW_STRING_CONVERTER);
    int labelWidth = rows.stream().mapToInt(r -> r.label().length()).max().orElse(0);
    int countWidth =
        rows.stream()
            .filter(Row::counted)
            .mapToInt(r -> Integer.toString(r.count()).length())
            .max()
            .orElse(1);

    List<String> lines = new ArrayList<>();
    lines.add("clew %s · MCP %s · %s".formatted(CLEW_VERSION, ProtocolVersion.CURRENT, transport));
    for (Row row : rows) {
      if (row.counted()) {
        String line = "  %-" + labelWidth + "s %" + countWidth + "d";
        String text = line.formatted(row.label(), row.count());
        lines.add(row.names().isEmpty() ? text : text + "  " + String.join(", ", row.names()));
      } else {
        lines.add(("  %-" + labelWidth + "s %s").formatted(row.label(), row.text()));
      }
    }
    return "\n" + String.join("\n", lines);
  }

  /**
   * The paths of the views, the URI after {@code ui://}: the method views, then the views loaded
   * from files, each in registration order.
   */
  private List<String> views() {
    List<String> paths = new ArrayList<>();
    resources.resources().stream()
        .map(resource -> resource.signature().uri())
        .filter(ViewUris::isView)
        .forEach(uri -> paths.add(ViewUris.path(uri)));
    resources.statics().stream()
        .map(StaticResource::descriptor)
        .filter(descriptor -> ViewUris.isView(descriptor.uri()))
        .forEach(descriptor -> paths.add(descriptor.name()));
    return paths;
  }

  /**
   * How many events there are, where the published ones are kept, how clients get them, and the
   * pinned commit they follow.
   */
  private String events(EventCatalog events) {
    EventStore store = context.getBeanProvider(EventStore.class).getObject();
    int count = events.all().size();
    return "%d %s · %s store · %s · beta (ext-events 537c03d)"
        .formatted(
            count,
            count == 1 ? "event" : "events",
            store instanceof InMemoryEventStore
                ? "in-memory (per node)"
                : nameOf(store, EventStore.class),
            context.getBeanProvider(EventStreams.class).getIfAvailable() == null
                ? "poll"
                : "poll and push");
  }

  /** The task store's class, marked not durable when it is clew's in-memory default. */
  private String taskStore() {
    TaskStore store = context.getBeanProvider(TaskStore.class).getObject();
    String name = nameOf(store, TaskStore.class);
    return store instanceof InMemoryTaskStore ? name + " (not durable)" : name;
  }

  /**
   * Whether observations are made: Micrometer skips every observation on a missing or no-op
   * registry, and on one with no handler.
   */
  private String observation() {
    ObservationRegistry registry = context.getBeanProvider(ObservationRegistry.class).getIfUnique();
    return registry == null || registry.isNoop() ? "off" : "on";
  }

  /**
   * Adds a row naming the application's bean of {@code type} when it has replaced clew's, which is
   * the one bean of that type and is not named {@code clewBean}.
   */
  private void replaced(List<Row> rows, String label, Class<?> type, String clewBean) {
    String[] names = context.getBeanNamesForType(type);
    if (names.length == 1 && !names[0].equals(clewBean)) {
      rows.add(Row.text(label, nameOf(context.getBean(names[0]), type) + " (replaced)"));
    }
  }

  /**
   * The simple name of a bean's class, seen through a Spring proxy, or of {@code type} when the
   * class has no name of its own (a lambda or an anonymous class).
   */
  static String nameOf(Object bean, Class<?> type) {
    Class<?> beanClass = ClassUtils.getUserClass(bean);
    return beanClass.isHidden() || beanClass.isAnonymousClass()
        ? type.getSimpleName()
        : beanClass.getSimpleName();
  }

  /**
   * The identity resolver over HTTP. Its own class, so that {@code clew-http}'s types are loaded
   * only when the HTTP transport is there.
   */
  private static final class HttpIdentity {

    /** The default resolver's bean, from {@code ClewHttpAutoConfiguration}. */
    private static final String DEFAULT_RESOLVER = "clewIdentityResolver";

    /** The JWT resolver's bean, from {@code ClewOAuth2AutoConfiguration}. */
    private static final String OAUTH2_RESOLVER = "clewOAuth2IdentityResolver";

    private HttpIdentity() {}

    /** Describes the one resolver, which the HTTP controller requires. */
    static String describe(ListableBeanFactory beans) {
      String name = beans.getBeanNamesForType(ClewIdentityResolver.class)[0];
      return switch (name) {
        case OAUTH2_RESOLVER -> "OAuth2 resource server (JWT)";
        case DEFAULT_RESOLVER ->
            beans.containsBean(SPRING_SECURITY_FILTER_CHAIN)
                ? "Spring Security principal"
                : "anonymous (no Spring Security)";
        default -> nameOf(beans.getBean(name), ClewIdentityResolver.class) + " (replaced)";
      };
    }
  }

  /**
   * A row with the names in registration order when there are at most {@value #MAX_NAMES}, and the
   * count alone otherwise.
   */
  private static <T> Row row(String label, List<T> entries, Function<T, String> name) {
    boolean listed = !entries.isEmpty() && entries.size() <= MAX_NAMES;
    return new Row(label, entries.size(), listed ? entries.stream().map(name).toList() : List.of());
  }

  private String encryption() {
    if (encryptionKeys.isEphemeral()) {
      return "ephemeral key";
    }
    int count = encryptionKeys.count();
    return count + (count == 1 ? " key" : " keys") + " configured";
  }

  /** The {@code build.version} of a build-info file, or {@code dev} when there is none. */
  static String version(URL buildInfo) {
    if (buildInfo == null) {
      return DEV_VERSION;
    }
    try (InputStream in = buildInfo.openStream()) {
      Properties info = new Properties();
      info.load(in);
      return info.getProperty("build.version", DEV_VERSION);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** What a completer completes, as {@code <prompt name or URI template>:<argument>}. */
  static String completionName(CompletionSignature signature) {
    return signature.ref().name() + ":" + signature.argument();
  }
}
