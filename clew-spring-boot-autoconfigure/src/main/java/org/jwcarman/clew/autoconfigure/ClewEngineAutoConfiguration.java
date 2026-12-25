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
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.prompt.ClewPromptTemplates;
import org.jwcarman.clew.autoconfigure.apps.ConventionViews;
import org.jwcarman.clew.autoconfigure.skills.SkillLoader;
import org.jwcarman.clew.autoconfigure.skills.SkillLocations;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.IconSources;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.skill.SkillCatalog;
import org.jwcarman.clew.engine.task.Heartbeat;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.model.Icon;
import org.jwcarman.clew.model.server.Implementation;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.task.SimpleAsyncTaskSchedulerBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * Auto-configures Clew's engine: the registries, the handler scanner (for {@code @ClewTool},
 * {@code @ClewPrompt}, {@code @ClewResource}, {@code @ClewResourceTemplate} and
 * {@code @ClewCompletion} methods) and the handlers for {@code server/discover}, {@code
 * tools/list}, {@code tools/call}, {@code prompts/list}, {@code prompts/get}, {@code
 * resources/list}, {@code resources/templates/list}, {@code resources/read} and {@code
 * completion/complete}. A primitive's methods are registered only when it has at least one entry.
 * The same goes for tasks: {@code tasks/get}, {@code tasks/update} and {@code tasks/cancel}, and
 * the advertised tasks extension, appear only when some tool is a {@code @ClewTask}. Likewise
 * {@code skills/list}, {@code skills/get} and {@code resources/directory/read}, and the advertised
 * skills extension, appear only when {@code clew.skills.locations} holds at least one skill. {@code
 * ClewEventsAutoConfiguration} adds events. It needs no web server.
 *
 * <p>Two Jackson mappers are in play. Clew's own {@link JsonMapper} writes only the MCP wire: the
 * JSON-RPC envelope, the {@code clew-model} records and the {@code requestState} token's envelope,
 * with the canonical form of the arguments it carries. The application never customizes it, so an
 * application-wide Jackson setting (a naming strategy, say) cannot change the MCP wire format. It
 * is deliberately not a bean: a {@code JsonMapper} bean would switch off the application's own
 * Jackson auto-configuration. Everything user-typed uses the binding mapper, which is the
 * application's {@code JsonMapper} bean (Boot's auto-configured one) or, when there is none, a
 * plain default {@code JsonMapper}: it binds tool arguments, writes structured results, {@code
 * ToolError} details, {@code ProtocolError} data, the values of a replay journal (step results and
 * elicited answers) and every {@code _meta} value (and a passthrough {@code structuredContent})
 * inside a model record a handler returns, reads a {@code @ClewTool(inputSchema)} or {@code
 * outputSchema} resource, and drives the schema generator, so the advertised schemas match what
 * binding accepts. The data of an error clew raises itself (such as "Resource not found") is
 * clew's, so clew's own mapper writes it. Clew never customizes the application's mapper, and it is
 * not an override seam of its own: configure Jackson as usual (for example {@code spring.jackson.*}
 * or a {@code JsonMapperBuilderCustomizer}). Its settings are the application's own choice: one
 * that changes a value's shape applies too, so with {@code WRAP_ROOT_VALUE} a structured result is
 * wrapped and no longer matches the generated {@code outputSchema}. A custom serializer or
 * deserializer is invisible to the schema generator: annotate the type, or supply
 * {@code @ClewTool(inputSchema)} or {@code @ClewTool(outputSchema)}. Prompt arguments, resource
 * template variables and completion values are strings, converted by the {@link StringConverter},
 * not by Jackson.
 *
 * <p>Observations use the application's one {@link ObservationRegistry} bean, and none without one;
 * two fail startup. A {@code GlobalObservationConvention} bean, which Boot registers on that
 * registry, names and keys them in place of the defaults. The duration buckets come from a separate
 * filter, in {@code ClewMetricsAutoConfiguration}.
 *
 * <p>Exactly nine beans are supported overrides: a user bean of type {@link ToolRegistry}, {@link
 * ExceptionTranslators}, {@link StringConverter}, {@link EncryptionKeys}, {@link TaskStore} or
 * {@link EventStore} replaces clew's (see those classes for what users may rely on, since they live
 * in internal packages), as does a {@link ClewPromptTemplates} bean, which swaps the prompt
 * template engine, a {@code ClewIdentityResolver} bean for the HTTP transport, and, with Spring
 * Security, an {@code IdentityAuthentications} bean. The transports' settings come from their
 * properties only. Every other bean is internal and is not an extension point: a plain user bean of
 * another clew type fails startup with {@code NoUniqueBeanDefinitionException}, and a
 * {@code @Primary} one, which Spring would silently prefer, is unsupported.
 */
@AutoConfiguration
@EnableConfigurationProperties(ClewProperties.class)
public class ClewEngineAutoConfiguration {

  private static final String DEFAULT_SERVER_NAME = "clew-server";
  private static final String DEFAULT_SERVER_VERSION = "0.0.0";

  /** The prefix of the heartbeat's thread name, followed by a counter. */
  static final String HEARTBEAT_THREAD_PREFIX = "clew-heartbeat-";

  /**
   * The prefix of each task execution's virtual thread name, followed by a counter. Public so a
   * test harness can tell a task's runner thread from a request's. Not part of clew's API; it may
   * change without notice.
   */
  public static final String TASK_THREAD_PREFIX = "clew-task-";

  /** The artifact id of a task store module, less the store's name. */
  private static final String TASK_STORE_MODULE_PREFIX = "clew-task-";

  /** The stdio transport's bean, defined by {@code ClewStdioAutoConfiguration}. */
  static final String STDIO_TRANSPORT_BEAN = "clewStdioTransport";

  /** The HTTP transport's controller bean, defined by {@code ClewHttpAutoConfiguration}. */
  static final String HTTP_CONTROLLER_BEAN = "clewHttpController";

  /** Clew's own mapper, for the MCP wire only. */
  private static final JsonMapper WIRE = JsonRpcCodec.wireMapper();

  /** The binding mapper when the application has no {@code JsonMapper} bean; never the wire's. */
  private static final JsonMapper DEFAULT_BINDING = JsonMapper.builder().build();

  @Bean
  JsonRpcCodec clewJsonRpcCodec() {
    return new JsonRpcCodec(WIRE);
  }

  @Bean
  MethodRegistry clewMethodRegistry() {
    return new MethodRegistry();
  }

  @Bean
  @ConditionalOnMissingBean
  ToolRegistry clewToolRegistry() {
    return new ToolRegistry();
  }

  @Bean
  PromptRegistry clewPromptRegistry() {
    return new PromptRegistry();
  }

  @Bean
  ResourceRegistry clewResourceRegistry() {
    return new ResourceRegistry();
  }

  @Bean
  CompletionRegistry clewCompletionRegistry(PromptRegistry prompts, ResourceRegistry resources) {
    return new CompletionRegistry(prompts, resources);
  }

  @Bean
  ToolSchemaGenerator clewToolSchemaGenerator(
      ObjectProvider<JsonMapper> applicationMapper, Environment environment) {
    return new ToolSchemaGenerator(
        binding(applicationMapper), environment::resolveRequiredPlaceholders);
  }

  @Bean
  ToolResultMapper clewToolResultMapper(
      ObjectProvider<JsonMapper> applicationMapper, ClewProperties properties) {
    return new ToolResultMapper(binding(applicationMapper), properties.tools().validateOutput());
  }

  /** Translators in Spring order, so {@code @Order} breaks ties between the same exception type. */
  @Bean
  @ConditionalOnMissingBean
  ExceptionTranslators clewExceptionTranslators(
      ObjectProvider<ClewExceptionTranslator<?>> translators) {
    List<ClewExceptionTranslator<?>> ordered = translators.orderedStream().toList();
    return new ExceptionTranslators(ordered);
  }

  /**
   * Converts prompt arguments, resource template variables and completer arguments with Spring's
   * conversion: Boot's {@link ApplicationConversionService} plus every {@code Converter}, {@code
   * GenericConverter} and {@code Formatter} bean, as Spring MVC converts a {@code @PathVariable}.
   */
  @Bean
  @ConditionalOnMissingBean
  StringConverter clewStringConverter(ListableBeanFactory beanFactory) {
    ApplicationConversionService conversions = new ApplicationConversionService();
    ApplicationConversionService.addBeans(conversions, beanFactory);
    return new ConversionServiceStringConverter(conversions);
  }

  /**
   * The prompt template engine: Spring placeholders that see only the values passed to {@code
   * render}, each inserted literally. It loads templates through the application's class loader. An
   * application's own {@link ClewPromptTemplates} bean replaces it.
   */
  @Bean
  @ConditionalOnMissingBean
  ClewPromptTemplates clewPromptTemplates(ResourceLoader resourceLoader) {
    return new PlaceholderPromptTemplates(resourceLoader.getClassLoader());
  }

  /** The one failure policy of every handler; not an override seam. */
  @Bean
  HandlerFailures clewHandlerFailures(
      ExceptionTranslators translators, ObjectProvider<JsonMapper> applicationMapper) {
    return new HandlerFailures(translators, WIRE, binding(applicationMapper));
  }

  /**
   * The keys that seal {@code requestState} tokens and event cursors: the configured ones, or an
   * ephemeral key when neither an active key nor a previous key is set. A blank active key, or
   * previous keys without an active key, fail startup; so does an active key given as a list, which
   * does not bind. An application's own {@link EncryptionKeys} bean replaces them, and then the
   * properties are not read.
   */
  @Bean
  @ConditionalOnMissingBean
  EncryptionKeys clewEncryptionKeys(ClewProperties properties, Environment environment) {
    ClewProperties.Encryption encryption = properties.encryption();
    if (encryption.activeKey() == null && encryption.previousKeys().isEmpty()) {
      if (isSet(environment, "clew.encryption.active-key")) {
        throw new IllegalStateException(
            "clew.encryption.active-key: must be one key, not a list or a map");
      }
      return EncryptionKeys.ephemeral();
    }
    try {
      return EncryptionKeys.of(encryption.activeKey(), encryption.previousKeys());
    } catch (IllegalArgumentException e) {
      // The message starts with which key is wrong, named as the property is.
      throw new IllegalStateException("clew.encryption." + e.getMessage(), e);
    }
  }

  /**
   * Fails startup if a key still has its {@code clew.replay} name, in any relaxed form: ignored, it
   * would leave the server on an ephemeral key. The value is neither resolved nor shown.
   */
  private static void rejectRenamedKeys(Environment environment) {
    for (String key : List.of("active-key", "previous-keys")) {
      if (isSet(environment, "clew.replay." + key)) {
        throw new IllegalStateException(
            "clew.replay.%s is now clew.encryption.%s, and the old name is not read; rename it"
                .formatted(key, key));
      }
    }
  }

  /** Whether a property, or anything below it, is set in any relaxed form. */
  private static boolean isSet(Environment environment, String property) {
    ConfigurationPropertyName name = ConfigurationPropertyName.of(property);
    for (ConfigurationPropertySource source : ConfigurationPropertySources.get(environment)) {
      if (source.getConfigurationProperty(name) != null
          || source.containsDescendantOf(name) == ConfigurationPropertyState.PRESENT) {
        return true;
      }
    }
    return false;
  }

  /**
   * The one clock of replay and tasks: tokens, leases and task states are all stamped by it. It is
   * the application's {@link Clock} bean, else the system UTC clock; two fail startup.
   */
  private static Clock clock(ObjectProvider<Clock> applicationClock) {
    return applicationClock.getIfAvailable(Clock::systemUTC);
  }

  /**
   * Where the engine reports its observations: the application's {@link ObservationRegistry} (Boot
   * auto-configures one), or none when there is no registry bean; two fail startup. Observations go
   * to Micrometer's own handlers, so a tracer, a meter registry or an audit handler registered on
   * the registry sees them.
   */
  @Bean
  ClewObservations clewObservations(
      ObjectProvider<ObservationRegistry> registry, ClewProperties properties) {
    return new ClewObservations(
        registry.getIfAvailable(() -> ObservationRegistry.NOOP),
        properties.observability().recordClientAddress());
  }

  /** What every round needs, whether it is a replayed request's or a task's. */
  @Bean
  Round.Services clewRoundServices(
      ClewProperties properties,
      ObjectProvider<JsonMapper> applicationMapper,
      Environment environment,
      ClewObservations observations) {
    // Here, not where the keys are made: an application's own keys replace that bean.
    rejectRenamedKeys(environment);
    ClewProperties.Replay replay = properties.replay();
    ReplaySettings settings =
        new ReplaySettings(
            replay.tokenTtl(),
            ClewProperties.intBytes(replay.maxJournalSize(), "clew.replay.max-journal-size"));
    JsonMapper binding = binding(applicationMapper);
    return new Round.Services(
        new ElicitationShapes(binding, environment::resolveRequiredPlaceholders),
        binding,
        WIRE,
        settings,
        observations);
  }

  /** The codec and every round share the one wire mapper, so they agree on canonical arguments. */
  @Bean
  Replay clewReplay(
      EncryptionKeys keys, Round.Services services, ObjectProvider<Clock> applicationClock) {
    return new Replay(new RequestStateCodec(keys, WIRE), services, clock(applicationClock));
  }

  /**
   * Where tasks live: in memory, unless a store module or the application supplies a {@link
   * TaskStore}, which is what lets tasks outlive a node and be taken over by another. The store
   * modules' auto-configurations run first, so when {@code clew.tasks.store} names a durable store
   * and this bean is still wanted, that store's module is absent or its auto-configuration is
   * excluded: startup fails rather than hide the mistake behind memory. A blank {@code
   * clew.tasks.store} binds as unset but matches no store's condition, so it fails here too rather
   * than pick memory over a durable module.
   */
  @Bean
  @ConditionalOnMissingBean(TaskStore.class)
  TaskStore clewTaskStore(ClewProperties properties, Environment environment) {
    String named = environment.getProperty("clew.tasks.store");
    if (named != null && named.isBlank()) {
      throw new IllegalStateException(
          "clew.tasks.store is blank; set it to memory, redis or jdbc, or remove it");
    }
    ClewProperties.TaskStoreType store = properties.tasks().store();
    if (store != null && store != ClewProperties.TaskStoreType.MEMORY) {
      String module = TASK_STORE_MODULE_PREFIX + store.name().toLowerCase(Locale.ROOT);
      throw new IllegalStateException(
          ("clew.tasks.store is %s, but no %s store is configured; add the"
                  + " org.jwcarman.clew:%s dependency (its auto-configuration not excluded), or set"
                  + " clew.tasks.store=memory")
              .formatted(store.name().toLowerCase(Locale.ROOT), module, module));
    }
    return new InMemoryTaskStore();
  }

  /**
   * The one {@link TaskSettings} of the application: the runner and the tool handlers must share
   * it, since a lease is fenced by its node ID. Without a configured {@code clew.tasks.node-id} a
   * random one is generated, once, here.
   */
  @Bean
  TaskSettings clewTaskSettings(ClewProperties properties) {
    ClewProperties.Tasks tasks = properties.tasks();
    return new TaskSettings(
        tasks.ttl(),
        tasks.pollInterval(),
        tasks.leaseDuration(),
        tasks.heartbeatInterval(),
        ClewProperties.intBytes(tasks.maxJournalSize(), "clew.tasks.max-journal-size"),
        tasks.nodeId() != null ? tasks.nodeId() : TaskSettings.randomNodeId(),
        new TaskSettings.Limits(
            tasks.maxRunning(),
            tasks.statusInterval(),
            tasks.maxAttempts(),
            tasks.maxActive(),
            tasks.maxActivePerOwner()));
  }

  /**
   * The heartbeat that renews this node's leases and looks for abandoned tasks, on schedulers of
   * clew's own: Boot's {@code TaskScheduler} bean exists only under {@code @EnableScheduling}. It
   * is built from Boot's {@link SimpleAsyncTaskSchedulerBuilder}, so {@code
   * spring.task.scheduling.*} and virtual threads apply, with its own thread name prefix, on a
   * daemon thread. Lazy, like everything that runs tasks: an application without a task tool never
   * starts it.
   */
  @Bean
  @Lazy
  SchedulerHeartbeat clewTaskHeartbeat(ObjectProvider<SimpleAsyncTaskSchedulerBuilder> builder) {
    return new SchedulerHeartbeat(
        builder
            .getIfAvailable(SimpleAsyncTaskSchedulerBuilder::new)
            .threadNamePrefix(HEARTBEAT_THREAD_PREFIX)
            .additionalCustomizers(scheduler -> scheduler.setDaemon(true)));
  }

  /** Closes the task runner, if it was created, as the context stops; see the class. */
  @Bean
  ClewTaskRunnerLifecycle clewTaskRunnerLifecycle() {
    return new ClewTaskRunnerLifecycle();
  }

  /**
   * Runs task executions, each on its own virtual thread. It is closed as the context stops, while
   * the store can still release its leases, and again (doing nothing) when it is destroyed:
   * executions are interrupted, not settled, and the leases of tasks that may be replayed are
   * released, so another node takes them over at once.
   */
  @Bean(destroyMethod = "close")
  @Lazy
  TaskRunner clewTaskRunner(
      TaskStore store,
      TaskSettings settings,
      Round.Services services,
      SchedulerHeartbeat heartbeat,
      ObjectProvider<Clock> applicationClock,
      ClewTaskRunnerLifecycle lifecycle) {
    ThreadFactory threads = Thread.ofVirtual().name(TASK_THREAD_PREFIX, 0).factory();
    TaskRunner runner =
        new TaskRunner(store, settings, services, clock(applicationClock), threads, heartbeat);
    lifecycle.manage(runner);
    return runner;
  }

  /**
   * What the tool handlers need to run a task tool as a task; built only when one is called for.
   */
  @Bean
  @Lazy
  ToolHandlers.Tasks clewToolTasks(
      TaskStore store,
      TaskRunner runner,
      TaskSettings settings,
      ObjectProvider<Clock> applicationClock) {
    return new ToolHandlers.Tasks(store, runner, settings, clock(applicationClock));
  }

  /**
   * The engine. Unless {@code clew.server.include-server-info} is {@code false} it adds the server
   * info to every final response: the name, version and title that {@code server/discover} reports,
   * without the icons, which only {@code server/discover} carries so that an embedded image never
   * rides on every response.
   */
  @Bean
  ClewEngine clewEngine(
      MethodRegistry methods,
      ClewHandlerScanner.Identity identity,
      ClewProperties properties,
      ClewObservations observations) {
    if (!properties.server().includeServerInfo()) {
      return new ClewEngine(methods, null, observations);
    }
    Implementation info = identity.serverInfo();
    Implementation withoutIcons =
        new Implementation(
            info.name(), info.title(), info.version(), info.description(), info.websiteUrl(), null);
    return new ClewEngine(methods, WIRE.valueToTree(withoutIcons), observations);
  }

  /**
   * The tool collaborators, with the loader of the views the tools link to, which reads {@code
   * ui/<path>.html} with the application's class loader.
   */
  @Bean
  ClewHandlerScanner.ToolServices clewToolServices(
      ToolRegistry tools,
      ToolSchemaGenerator schemas,
      ToolResultMapper resultMapper,
      ExceptionTranslators translators,
      ClewProperties properties,
      ResourceLoader resourceLoader) {
    return new ClewHandlerScanner.ToolServices(
        tools,
        schemas,
        resultMapper,
        translators,
        properties.tools().validateInput(),
        new ConventionViews(properties.apps(), resourceLoader.getClassLoader()));
  }

  /**
   * The skills under {@code clew.skills.locations}, found and read once at startup; a skill that
   * cannot be served fails startup.
   */
  @Bean
  SkillCatalog clewSkills(ClewProperties properties, ApplicationContext context) {
    return new SkillLoader(
            properties.skills().locations(),
            properties.skills().ttl(),
            context,
            SkillLocations.applicationClasses(context))
        .load();
  }

  @Bean
  ClewHandlerScanner.HandlerServices clewHandlerServices(
      ClewHandlerScanner.ToolServices tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions,
      HandlerFailures failures,
      StringConverter strings,
      ClewHandlerScanner.Execution execution) {
    return new ClewHandlerScanner.HandlerServices(
        tools, prompts, resources, completions, failures, strings, execution);
  }

  /**
   * How handlers run: the replay, the task services, and the method-security access when Spring
   * Security supplies one, else every handler open.
   */
  @Bean
  ClewHandlerScanner.Execution clewHandlerExecution(
      Replay replay,
      ObjectProvider<ToolHandlers.Tasks> tasks,
      ObjectProvider<HandlerAccess> access) {
    return new ClewHandlerScanner.Execution(
        replay, tasks, access.getIfAvailable(() -> HandlerAccess.OPEN));
  }

  /**
   * The heartbeat on Spring schedulers, one for each {@link #every} call, which log whatever a tick
   * throws, an {@link Error} included, and keep the schedule. The first tick runs one interval
   * after the schedule starts. The schedulers are not beans of their own, so the context never
   * starts one eagerly as a lifecycle bean; they are shut down when this bean is destroyed.
   */
  static final class SchedulerHeartbeat implements Heartbeat, AutoCloseable {

    private final SimpleAsyncTaskSchedulerBuilder builder;
    private final List<SimpleAsyncTaskScheduler> schedulers = new CopyOnWriteArrayList<>();

    SchedulerHeartbeat(SimpleAsyncTaskSchedulerBuilder builder) {
      this.builder = builder;
    }

    @Override
    public Handle every(Duration interval, Runnable tick) {
      // One each: a scheduler runs its fixed-delay ticks on its one thread, where a slow tick would
      // hold up the others.
      SimpleAsyncTaskScheduler scheduler = builder.build();
      schedulers.add(scheduler);
      // A number for each, so that a thread dump tells them apart.
      scheduler.setThreadNamePrefix(HEARTBEAT_THREAD_PREFIX + schedulers.size() + "-");
      ScheduledFuture<?> runs =
          scheduler.scheduleWithFixedDelay(
              tick, scheduler.getClock().instant().plus(interval), interval);
      return () -> runs.cancel(false);
    }

    @Override
    public void close() {
      schedulers.forEach(SimpleAsyncTaskScheduler::close);
    }
  }

  /** What {@code server/discover} reports: the identity, built once, and the instructions. */
  @Bean
  ClewHandlerScanner.Identity clewServerIdentity(
      ClewProperties properties,
      Environment environment,
      ObjectProvider<BuildProperties> buildProperties) {
    ClewProperties.Server server = properties.server();
    return new ClewHandlerScanner.Identity(
        serverInfo(server, environment, buildProperties.getIfAvailable()),
        StringUtils.hasText(server.instructions()) ? server.instructions() : null);
  }

  // Not lazy: under spring.main.lazy-initialization nothing else would ever ask for the scanner,
  // and no handler would be registered.
  @Bean
  @Lazy(false)
  ClewHandlerScanner clewHandlerScanner(
      ConfigurableListableBeanFactory beanFactory,
      ClewHandlerScanner.HandlerServices services,
      MethodRegistry methods,
      ClewHandlerScanner.Identity identity,
      EncryptionKeys encryptionKeys,
      Environment environment,
      ObjectProvider<JsonMapper> applicationMapper) {
    return new ClewHandlerScanner(
        beanFactory,
        services,
        methods,
        encryptionKeys,
        identity,
        new ClewHandlerScanner.Mappers(WIRE, binding(applicationMapper)),
        environment);
  }

  /**
   * The startup banner, logged when the application has started unless {@code clew.banner.enabled}
   * is {@code false}.
   */
  @Bean
  @Lazy(false)
  @ConditionalOnProperty(name = "clew.banner.enabled", matchIfMissing = true)
  ClewStartupBanner clewStartupBanner(
      ToolRegistry tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions,
      EncryptionKeys encryptionKeys,
      ClewProperties properties,
      ApplicationContext context) {
    return new ClewStartupBanner(
        tools,
        prompts,
        resources,
        completions,
        encryptionKeys,
        transport(context, properties),
        context);
  }

  /**
   * How clients reach the server, as the banner says it: the transport whose auto-configuration
   * defined its bean, else engine only.
   */
  private static String transport(ListableBeanFactory beans, ClewProperties properties) {
    if (beans.containsBeanDefinition(STDIO_TRANSPORT_BEAN)) {
      return "stdio";
    }
    if (beans.containsBeanDefinition(HTTP_CONTROLLER_BEAN)) {
      return "Streamable HTTP at " + properties.http().path();
    }
    return "engine only";
  }

  /**
   * The binding mapper: the application's {@code JsonMapper} bean, else a plain default. Two
   * candidates with no primary one fail startup, as they would for any other single-bean lookup.
   */
  private static JsonMapper binding(ObjectProvider<JsonMapper> applicationMapper) {
    return applicationMapper.getIfAvailable(() -> DEFAULT_BINDING);
  }

  private static Implementation serverInfo(
      ClewProperties.Server server, Environment environment, BuildProperties build) {
    String name =
        StringUtils.hasText(server.name())
            ? server.name()
            : environment.getProperty("spring.application.name", DEFAULT_SERVER_NAME);
    List<Icon> icons = icons(server);
    return new Implementation(
        name, server.title(), version(server, build), null, null, icons.isEmpty() ? null : icons);
  }

  /**
   * The server's icons, at most {@link IconSources#MAX_ICONS}, each {@code src} present, checked
   * and named by its property if it is unsafe.
   */
  private static List<Icon> icons(ClewProperties.Server server) {
    IconSources.requireCount("The server's clew.server.icons", server.icons().size());
    List<Icon> icons = new ArrayList<>();
    for (int i = 0; i < server.icons().size(); i++) {
      ClewProperties.Icon icon = server.icons().get(i);
      String property = "The server icon clew.server.icons[%d].src".formatted(i);
      if (icon.src() == null) {
        throw new IllegalStateException(property + " is missing");
      }
      icons.add(
          IconSources.icon(property, icon.src(), icon.mimeType(), icon.sizes(), icon.theme()));
    }
    return icons;
  }

  /** The configured version, else the build-info's, else {@code 0.0.0}. */
  private static String version(ClewProperties.Server server, BuildProperties build) {
    if (StringUtils.hasText(server.version())) {
      return server.version();
    }
    if (build != null && StringUtils.hasText(build.getVersion())) {
      return build.getVersion();
    }
    return DEFAULT_SERVER_VERSION;
  }
}
