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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.ClewInteractiveContext;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.apps.ConventionViews;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.apps.ViewUris;
import org.jwcarman.clew.engine.completion.CompletionHandlers;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.completion.CompletionResultMapper;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.completion.RegisteredCompletion;
import org.jwcarman.clew.engine.discover.DiscoverHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.event.EventBean;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.jwcarman.clew.engine.event.EventHandlers;
import org.jwcarman.clew.engine.event.EventsExtension;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.prompt.PromptHandlers;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.prompt.PromptResultMapper;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.prompt.RegisteredPrompt;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.resource.RegisteredResource;
import org.jwcarman.clew.engine.resource.RegisteredResourceTemplate;
import org.jwcarman.clew.engine.resource.ResourceHandlers;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.ResourceResultMapper;
import org.jwcarman.clew.engine.resource.ResourceSignature;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;
import org.jwcarman.clew.engine.skill.SkillCatalog;
import org.jwcarman.clew.engine.skill.SkillHandlers;
import org.jwcarman.clew.engine.skill.SkillsExtension;
import org.jwcarman.clew.engine.task.wire.TaskHandlers;
import org.jwcarman.clew.engine.task.wire.TasksExtension;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.server.Implementation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Finds the clew handler methods ({@code @ClewTool}, {@code @ClewPrompt}, {@code @ClewResource},
 * {@code @ClewResourceTemplate} and {@code @ClewCompletion}) of every singleton bean in one pass
 * once all singletons exist, then registers, in order: the tools, the prompts, the resources, the
 * resource templates, the views the tools link to that no method declares (loaded by {@link
 * ConventionViews}), the skill files (unlisted resources from the {@link SkillCatalog} bean), the
 * completers (which are checked against the prompts and templates), their JSON-RPC handlers, the
 * Skills methods, the Events methods (from the {@link EventCatalog} bean, when events are enabled),
 * and {@code server/discover}. A primitive with no entry registers no method and is not advertised;
 * the same goes for skills and events.
 *
 * <p>This runs in {@link SmartInitializingSingleton#afterSingletonsInstantiated()}, which is the
 * end of context refresh's singleton phase, so it completes before the embedded web server starts
 * accepting requests. Only the search for lost tasks starts later, once the context is refreshed:
 * it runs task tools with no request, and they may need a bean that starts with the context.
 *
 * <p>A handler's signature comes from the bean's user class, but the handler is invoked on the bean
 * itself, so advice such as {@code @Transactional} still applies. That needs a class-based (CGLIB)
 * proxy; a JDK dynamic proxy hides the handler methods, so a bean like that fails startup, as does
 * a {@code final} handler method on a proxied bean. A non-singleton bean or a {@code FactoryBean}
 * product with handler methods is skipped with a warning naming it.
 *
 * <p>Run from AOT-generated code (a native image), it scans only the beans {@link
 * ClewHandlerAotProcessor} marked with {@link #HAS_HANDLERS} at build time: the image has no
 * reflection metadata for the methods of any other bean.
 */
final class ClewHandlerScanner
    implements SmartInitializingSingleton, ApplicationListener<ContextRefreshedEvent> {

  /** The kind of a tool's input schema, as the schema messages name it. */
  private static final String INPUT = "input";

  private static final Logger LOG = LoggerFactory.getLogger(ClewHandlerScanner.class);

  /** The bean-definition attribute that marks, at build time, a bean with handler methods. */
  static final String HAS_HANDLERS = ClewHandlerScanner.class.getName() + ".hasHandlers";

  /** Every clew handler annotation the scanner looks for. */
  private static final List<Class<? extends Annotation>> HANDLER_ANNOTATIONS =
      List.of(
          ClewTool.class,
          ClewPrompt.class,
          ClewResource.class,
          ClewResourceTemplate.class,
          ClewCompletion.class);

  /** One handler method found on a bean, waiting to be registered. */
  private record Found(String beanName, Class<?> userClass, Method method, Object bean) {
    /** Names the bean and the method, for a startup error. */
    String declaration() {
      return "bean '%s' (%s.%s)"
          .formatted(beanName, method.getDeclaringClass().getName(), method.getName());
    }
  }

  /**
   * The tool-only collaborators: the registry, the schema generator, the result mapper, the
   * exception translators that turn a tool's exception into an error result, whether each call's
   * arguments are checked against the tool's input schema, and the loader of the views the tools
   * link to.
   */
  record ToolServices(
      ToolRegistry tools,
      ToolSchemaGenerator schemas,
      ToolResultMapper resultMapper,
      ExceptionTranslators translators,
      boolean validateInput,
      ConventionViews views) {}

  /**
   * How a registered handler is run: the replay that begins each round of a request that may ask
   * for input, what runs a task tool as a task, which is asked for only when some tool is one, and
   * the access that gives each handler its gate.
   */
  record Execution(Replay replay, ObjectProvider<ToolHandlers.Tasks> tasks, HandlerAccess access) {}

  /**
   * Everything the scanner registers handlers with: the tool collaborators, the prompt, resource
   * and completion registries, the failure policy of prompts, resources and completions, {@code
   * strings}, which converts the arguments of prompts, resource templates and completers, and how
   * each handler is run.
   */
  record HandlerServices(
      ToolServices tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions,
      HandlerFailures failures,
      StringConverter strings,
      Execution execution) {}

  /**
   * The two mappers: {@code wire} is clew's own, which writes the MCP results; {@code binding} is
   * the application's, which binds tool arguments and reads a user-supplied input schema.
   */
  record Mappers(ObjectMapper wire, ObjectMapper binding) {}

  /**
   * What {@code server/discover} says about the server: its identity and, when there are any, its
   * instructions (null for none).
   */
  record Identity(Implementation serverInfo, String instructions) {}

  private final ConfigurableListableBeanFactory beanFactory;
  private final ToolRegistry tools;
  private final ToolSchemaGenerator schemas;
  private final ToolResultMapper resultMapper;
  private final ExceptionTranslators translators;
  private final boolean validateInput;
  private final ConventionViews views;
  private final PromptRegistry prompts;
  private final ResourceRegistry resources;
  private final CompletionRegistry completions;
  private final HandlerFailures failures;
  private final StringConverter strings;
  private final Replay replay;
  private final ObjectProvider<ToolHandlers.Tasks> taskServices;
  private final HandlerAccess access;
  private final MethodRegistry methods;
  private final EncryptionKeys encryptionKeys;
  private final Identity identity;
  private final ObjectMapper wire;
  private final ObjectMapper binding;
  private final AnnotationText annotationText;

  /** Starts the search for lost tasks; does nothing without a task tool. */
  private Runnable startTaskSearch = () -> {};

  /**
   * {@code mappers} holds clew's own mapper, which writes the MCP results, and the application's,
   * which binds tool arguments and reads a user-supplied input schema. {@code environment} resolves
   * the placeholders in handler titles and descriptions, and nowhere else.
   */
  ClewHandlerScanner(
      ConfigurableListableBeanFactory beanFactory,
      HandlerServices services,
      MethodRegistry methods,
      EncryptionKeys encryptionKeys,
      Identity identity,
      Mappers mappers,
      Environment environment) {
    this.beanFactory = beanFactory;
    this.tools = services.tools().tools();
    this.schemas = services.tools().schemas();
    this.resultMapper = services.tools().resultMapper();
    this.translators = services.tools().translators();
    this.validateInput = services.tools().validateInput();
    this.views = services.tools().views();
    this.prompts = services.prompts();
    this.resources = services.resources();
    this.completions = services.completions();
    this.failures = services.failures();
    this.strings = services.strings();
    this.replay = services.execution().replay();
    this.taskServices = services.execution().tasks();
    this.access = services.execution().access();
    this.methods = methods;
    this.encryptionKeys = encryptionKeys;
    this.identity = identity;
    this.wire = mappers.wire();
    this.binding = mappers.binding();
    this.annotationText = environment::resolveRequiredPlaceholders;
  }

  @Override
  public void afterSingletonsInstantiated() {
    List<Found> found = new ArrayList<>();
    boolean onlyMarked = AotDetector.useGeneratedArtifacts();
    for (String beanName : beanFactory.getBeanDefinitionNames()) {
      if (!onlyMarked || isMarked(beanName)) {
        scan(beanName, found);
      }
    }
    registerTools(found);
    registerPrompts(found);
    registerResources(found);
    registerResourceTemplates(found);
    AppViews apps = views.register(tools, resources);
    // After the method resources, so a method at a skill file's URI is named first in the clash.
    SkillCatalog skills =
        beanFactory.getBeanProvider(SkillCatalog.class).getIfAvailable(SkillCatalog::none);
    skills.registerFiles(resources);
    registerCompletions(found);
    warnIfEphemeralKey(found);
    boolean anyTasks = tools.all().stream().anyMatch(tool -> tool.taskOptions().isPresent());
    ToolHandlers.Tasks tasks = anyTasks ? taskServices.getObject() : null;
    ToolHandlers toolHandlers =
        new ToolHandlers(
            tools,
            resultMapper,
            translators,
            failures,
            wire,
            replay,
            new ToolHandlers.Options(tasks, validateInput, apps));
    toolHandlers.registerWith(methods);
    if (tasks != null) {
      new TaskHandlers(
              tasks.store(),
              tasks.runner(),
              tasks.settings(),
              toolHandlers::workFor,
              wire,
              tasks.clock())
          .registerWith(methods);
      startTaskSearch = () -> tasks.runner().takeOverAbandoned(toolHandlers::workFor);
    }
    new PromptHandlers(prompts, new PromptResultMapper(binding), failures, wire, replay)
        .registerWith(methods);
    new ResourceHandlers(
            resources,
            new ResourceResultMapper(binding, SpringResources.RETURN_TYPE),
            failures,
            wire,
            replay,
            apps)
        .registerWith(methods);
    new SkillHandlers(skills, wire).registerWith(methods);
    new CompletionHandlers(completions, new CompletionResultMapper(binding), failures, wire, replay)
        .registerWith(methods);
    // Asked for only now, so that the catalog gets the application's beans once they all exist.
    EventCatalog events = beanFactory.getBeanProvider(EventCatalog.class).getIfAvailable();
    boolean anyEvents = events != null && !events.isEmpty();
    if (anyEvents) {
      beanFactory.getBean(EventHandlers.class).registerWith(methods);
      events.all().forEach(event -> logRegistered(event.declaration()));
    }
    // Capabilities are computed after registration: they depend on which primitives have entries.
    Map<String, Map<String, Object>> extensions = new LinkedHashMap<>();
    if (anyTasks) {
      extensions.put(TasksExtension.ID, Map.of());
    }
    if (anyViews()) {
      extensions.put(AppsExtension.ID, Map.of("mimeTypes", List.of(AppsExtension.MIME_TYPE)));
    }
    if (!skills.isEmpty()) {
      extensions.put(SkillsExtension.ID, SkillsExtension.settings());
    }
    if (anyEvents) {
      extensions.put(EventsExtension.ID, EventsExtension.settings());
    }
    new DiscoverHandler(
            identity.serverInfo(),
            DiscoverHandler.capabilitiesFor(tools, prompts, resources, completions, extensions),
            wire,
            identity.instructions())
        .registerWith(methods);
    LOG.debug(
        "Registered {} Clew tool(s), {} prompt(s), {} resource(s), {} resource template(s) and {}"
            + " completer(s)",
        tools.all().size(),
        prompts.all().size(),
        resources.resources().size(),
        resources.templates().size(),
        completions.all().size());
  }

  /**
   * Starts the search for lost tasks, once every lifecycle bean and the web server have started, as
   * Spring does its {@code @Scheduled} methods. It does not wait for a first call: after a restart,
   * tasks may be left that no client reads again. A child context's event reaches this listener
   * too, perhaps before this context has started, and is ignored.
   */
  @Override
  public void onApplicationEvent(ContextRefreshedEvent event) {
    if (event.getApplicationContext().getAutowireCapableBeanFactory() == beanFactory) {
      startTaskSearch.run();
    }
  }

  /** Whether any view is registered: a convention view or a method {@code ui://} resource. */
  private boolean anyViews() {
    return resources.statics().stream().anyMatch(view -> ViewUris.isView(view.uri()))
        || resources.resources().stream()
            .anyMatch(resource -> ViewUris.isView(resource.signature().uri()));
  }

  /**
   * Warns once when the encryption key is ephemeral and some handler takes a {@link
   * ClewInteractiveContext}, the only way a request can wait for input. It is logged here, once
   * every handler is known and registered, because only the scanner can tell which signatures take
   * a context.
   */
  private void warnIfEphemeralKey(List<Found> found) {
    if (encryptionKeys.isEphemeral() && anyTakesInteractiveContext(found)) {
      LOG.warn(
          "No encryption key is configured; using an ephemeral key. Requests waiting for input will"
              + " not survive a restart or work across nodes. Configure an encryption key, usually"
              + " with clew.encryption.active-key (generate one with openssl rand -base64 32).");
    }
  }

  private static boolean anyTakesInteractiveContext(List<Found> found) {
    return found.stream()
        .anyMatch(handler ->
            Arrays.stream(handler.method().getParameterTypes())
                .anyMatch(ClewInteractiveContext.class::isAssignableFrom));
  }

  private void registerTools(List<Found> found) {
    for (Found handler : annotated(found, ClewTool.class)) {
      ToolSignature signature =
          ToolSignature.of(handler.method(), handler.userClass(), annotationText);
      ClewTool annotation = handler.method().getAnnotation(ClewTool.class);
      String inputSchema = annotation.inputSchema();
      String outputSchema = annotation.outputSchema();
      RegisteredTool tool =
          RegisteredTool.of(
              signature,
              schemas,
              handler.bean(),
              binding,
              !inputSchema.isEmpty(),
              !outputSchema.isEmpty());
      RegisteredTool withInput =
          inputSchema.isEmpty() ? tool : withInputSchema(tool, handler, inputSchema);
      RegisteredTool registered =
          outputSchema.isEmpty()
              ? withInput
              : withInput.withOutputSchema(
                  schemaResource(withInput, handler, "output", outputSchema));
      ClewTask task = handler.method().getAnnotation(ClewTask.class);
      RegisteredTool withTask = task == null ? registered : registered.withTask(task);
      tools.register(withTask.withGate(access.gate(signature.handler(), handler.bean())));
      logRegistered("tool", signature.name(), handler);
    }
  }

  /**
   * Replaces the generated input schema with the one in the classpath resource {@code path},
   * resolved with the bean class's class loader. The schema is user text, so the binding mapper
   * reads it.
   */
  private RegisteredTool withInputSchema(RegisteredTool tool, Found handler, String path) {
    ObjectNode schema = schemaResource(tool, handler, INPUT, path);
    try {
      return tool.withInputSchema(schema);
    } catch (IllegalStateException e) {
      throw new IllegalStateException(
          schemaSubject(tool, handler, INPUT, path) + " does not agree with the method", e);
    }
  }

  /**
   * Reads the {@code kind} ({@code input} or {@code output}) schema of {@code tool} from the
   * classpath resource {@code path}, resolved with the bean class's class loader. The schema is
   * user text, so the binding mapper reads it. An input schema's root must be {@code "type":
   * "object"}, which {@link RegisteredTool#withInputSchema} checks; an output schema may be any
   * JSON Schema, so only a JSON object is required here.
   */
  private ObjectNode schemaResource(RegisteredTool tool, Found handler, String kind, String path) {
    String subject = schemaSubject(tool, handler, kind, path);
    ClassPathResource resource = new ClassPathResource(path, handler.userClass().getClassLoader());
    if (!resource.exists()) {
      throw new IllegalStateException(
          subject
              + " was not found on the classpath; give a path from the classpath root, such as"
              + " \"schemas/my-tool.json\"");
    }
    JsonNode schema;
    try {
      schema = binding.readTree(resource.getContentAsByteArray());
    } catch (IOException e) {
      throw new UncheckedIOException(subject + " could not be read", e);
    } catch (JacksonException e) {
      throw new IllegalStateException(subject + " is not valid JSON", e);
    }
    if (!(schema instanceof ObjectNode object)) {
      throw new IllegalStateException(
          subject
              + (kind.equals(INPUT)
                  ? " must hold a JSON object whose root is \"type\": \"object\""
                  : " must hold a JSON object, a JSON Schema"));
    }
    return object;
  }

  private static String schemaSubject(
      RegisteredTool tool, Found handler, String kind, String path) {
    return "Tool '%s' declared by %s: its %s schema resource '%s'"
        .formatted(tool.signature().name(), handler.declaration(), kind, path);
  }

  private void registerPrompts(List<Found> found) {
    for (Found handler : annotated(found, ClewPrompt.class)) {
      PromptSignature signature =
          PromptSignature.of(handler.method(), handler.userClass(), strings, annotationText);
      ValidatedArguments.require("Prompt method", signature.handler(), handler.bean());
      prompts.register(
          RegisteredPrompt.of(signature, handler.bean(), strings)
              .withGate(access.gate(signature.handler(), handler.bean())));
      logRegistered("prompt", signature.name(), handler);
    }
  }

  private void registerResources(List<Found> found) {
    for (Found handler : annotated(found, ClewResource.class)) {
      ResourceSignature signature =
          ResourceSignature.of(
              handler.method(), handler.userClass(), annotationText, SpringResources.RETURN_TYPE);
      resources.register(
          RegisteredResource.of(signature, handler.bean())
              .withGate(access.gate(signature.handler(), handler.bean())));
      logRegistered("resource", signature.name(), handler);
    }
  }

  /**
   * Registers the resource templates. Two that differ only in their variable names would match the
   * same URIs, so the registry refuses the second, naming both methods.
   */
  private void registerResourceTemplates(List<Found> found) {
    for (Found handler : annotated(found, ClewResourceTemplate.class)) {
      ResourceTemplateSignature signature =
          ResourceTemplateSignature.of(
              handler.method(),
              handler.userClass(),
              strings,
              annotationText,
              SpringResources.RETURN_TYPE);
      ValidatedArguments.require("Resource template method", signature.handler(), handler.bean());
      resources.register(
          RegisteredResourceTemplate.of(signature, handler.bean(), strings)
              .withGate(access.gate(signature.handler(), handler.bean())));
      logRegistered("resource template", signature.name(), handler);
    }
  }

  /**
   * Registers the completers. The registry checks each against its prompt or template, and refuses
   * a second completer of the same argument, naming both methods.
   */
  private void registerCompletions(List<Found> found) {
    for (Found handler : annotated(found, ClewCompletion.class)) {
      CompletionSignature signature =
          CompletionSignature.of(handler.method(), handler.userClass(), strings, annotationText);
      ValidatedArguments.require("Completion method", signature.handler(), handler.bean());
      completions.register(
          RegisteredCompletion.of(signature, handler.bean(), strings)
              .withGate(access.gate(signature.handler(), handler.bean())));
      logRegistered("completion", ClewStartupBanner.completionName(signature), handler);
    }
  }

  /** Logs one event at DEBUG, naming its beans, so that a missing access bean can be seen. */
  private static void logRegistered(EventDeclaration event) {
    LOG.debug(
        "Registered event '{}' → {} (access: {}, predicate: {}, source: {})",
        event.name(),
        event.payloadType().getName(),
        beanClass(event.access()),
        beanClass(event.predicate()),
        beanClass(event.source()));
  }

  private static String beanClass(EventBean<?> bean) {
    return bean == null ? "none" : bean.beanClass().getName();
  }

  /**
   * Logs one handler at DEBUG, so a large server stays quiet by default, naming the handler method
   * as {@code HandlerMethod.describe} does: its class and its method.
   */
  private static void logRegistered(String kind, String name, Found handler) {
    LOG.debug(
        "Registered {} '{}' → {}.{}",
        kind,
        name,
        handler.userClass().getName(),
        handler.method().getName());
  }

  private static List<Found> annotated(List<Found> found, Class<? extends Annotation> annotation) {
    return found.stream().filter(f -> f.method().isAnnotationPresent(annotation)).toList();
  }

  private boolean isMarked(String beanName) {
    return Boolean.TRUE.equals(
        beanFactory.getMergedBeanDefinition(beanName).getAttribute(HAS_HANDLERS));
  }

  private void scan(String beanName, List<Found> found) {
    BeanDefinition definition = beanFactory.getMergedBeanDefinition(beanName);
    if (definition.isAbstract()) {
      return;
    }
    if (!definition.isSingleton()) {
      warnIfHandlers(
          beanName,
          "is %s-scoped; clew registers handlers only from singleton beans"
              .formatted(scope(definition)));
      return;
    }
    if (beanFactory.isFactoryBean(beanName)) {
      // A scoped proxy is a FactoryBean too; its target bean was already warned about above.
      if (!beanFactory.containsBeanDefinition(ScopedProxyUtils.getTargetBeanName(beanName))) {
        warnIfHandlers(
            beanName,
            "is produced by a FactoryBean; clew registers handlers only from singleton beans"
                + " declared directly");
      }
      return;
    }
    Object existing = beanFactory.getSingleton(beanName);
    Class<?> userClass =
        existing != null
            ? AopProxyUtils.ultimateTargetClass(existing)
            : userClass(beanFactory.getType(beanName, false));
    if (userClass == null) {
      // Spring cannot tell the bean's type without creating it, so there are no methods to scan.
      return;
    }
    warnAboutInterfaceOnlyHandlers(beanName, userClass);
    List<Method> handlerMethods = handlerMethods(userClass);
    requireToolForClassApp(beanName, userClass, handlerMethods);
    if (handlerMethods.isEmpty()) {
      return;
    }
    Object bean = existing != null ? existing : beanFactory.getBean(beanName);
    if (AopUtils.isJdkDynamicProxy(bean)) {
      throw new IllegalStateException(
          ("Bean '%s' is a JDK dynamic proxy, which hides the %s methods of its target class %s."
                  + " Use class-based proxies instead, for example"
                  + " spring.aop.proxy-target-class=true.")
              .formatted(beanName, annotationNames(handlerMethods), userClass.getName()));
    }
    boolean proxied = AopUtils.isAopProxy(bean);
    for (Method method : handlerMethods) {
      requireToolForTask(beanName, userClass, method);
      requireToolForApp(beanName, userClass, method);
      requireOnePrimitive(beanName, userClass, method);
      if (proxied && Modifier.isFinal(method.getModifiers())) {
        throw new IllegalStateException(
            ("Bean '%s' is a proxy, but its %s method %s.%s is final, so the proxy cannot"
                    + " intercept it: it would run against the proxy's own empty fields. Remove"
                    + " final from the method.")
                .formatted(
                    beanName,
                    annotationNames(List.of(method)),
                    userClass.getName(),
                    method.getName()));
      }
      found.add(new Found(beanName, userClass, method, bean));
    }
  }

  /** {@code @ClewTask} only qualifies a tool, so on a method without {@code @ClewTool} it fails. */
  private static void requireToolForTask(String beanName, Class<?> userClass, Method method) {
    if (method.isAnnotationPresent(ClewTask.class) && !method.isAnnotationPresent(ClewTool.class)) {
      throw new IllegalStateException(
          ("Bean '%s': method %s.%s is annotated with @ClewTask but not with @ClewTool. Add"
                  + " @ClewTool, which makes it a tool, or remove @ClewTask.")
              .formatted(beanName, userClass.getName(), method.getName()));
    }
  }

  /** {@code @ClewApp} only links a tool, so on a method without {@code @ClewTool} it fails. */
  private static void requireToolForApp(String beanName, Class<?> userClass, Method method) {
    if (method.isAnnotationPresent(ClewApp.class) && !method.isAnnotationPresent(ClewTool.class)) {
      throw new IllegalStateException(
          ("Bean '%s': method %s.%s is annotated with @ClewApp but not with @ClewTool. Add"
                  + " @ClewTool, which makes it a tool, or remove @ClewApp.")
              .formatted(beanName, userClass.getName(), method.getName()));
    }
  }

  /**
   * A class-level {@code @ClewApp} links the bean's tools, so on a bean with no {@code @ClewTool}
   * method it fails.
   */
  private static void requireToolForClassApp(
      String beanName, Class<?> userClass, List<Method> handlerMethods) {
    if (userClass.isAnnotationPresent(ClewApp.class)
        && handlerMethods.stream().noneMatch(m -> m.isAnnotationPresent(ClewTool.class))) {
      throw new IllegalStateException(classAppWithoutToolMessage(beanName, userClass));
    }
  }

  /**
   * The startup failure for a class-level {@code @ClewApp} on a bean with no {@code @ClewTool}
   * method; {@link ClewHandlerAotProcessor} fails the build with the same text.
   */
  static String classAppWithoutToolMessage(String beanName, Class<?> userClass) {
    return ("Bean '%s': class %s is annotated with @ClewApp but has no @ClewTool method. Add"
            + " @ClewTool to the methods the view's tools are, or remove @ClewApp.")
        .formatted(beanName, userClass.getName());
  }

  /** A method is one handler: two or more handler annotations on it fail startup. */
  private static void requireOnePrimitive(String beanName, Class<?> userClass, Method method) {
    long count = HANDLER_ANNOTATIONS.stream().filter(method::isAnnotationPresent).count();
    if (count > 1) {
      throw new IllegalStateException(
          ("Bean '%s': method %s.%s carries %s, but a method can be only one kind of handler."
                  + " Keep one annotation and move the other to its own method.")
              .formatted(
                  beanName,
                  userClass.getName(),
                  method.getName(),
                  annotationNames(List.of(method))));
    }
  }

  /**
   * Warns, naming the bean, when a bean clew cannot register handlers from has handler methods. It
   * may be intentional, so startup goes on.
   */
  private void warnIfHandlers(String beanName, String reason) {
    Class<?> type = userClass(beanFactory.getType(beanName, false));
    if (type == null) {
      // Spring cannot tell the bean's type without creating it, so there are no methods to check.
      return;
    }
    List<Method> handlerMethods = handlerMethods(type);
    if (!handlerMethods.isEmpty() && LOG.isWarnEnabled()) {
      LOG.warn(
          "Bean '{}' ({}) has {} methods but {}, so they are not registered.",
          beanName,
          type.getName(),
          annotationNames(handlerMethods),
          reason);
    }
  }

  private static String scope(BeanDefinition definition) {
    String scope = definition.getScope();
    return scope == null || scope.isEmpty() ? BeanDefinition.SCOPE_PROTOTYPE : scope;
  }

  /** Warns about a clew handler annotation on an interface method whose implementation lacks it. */
  private static void warnAboutInterfaceOnlyHandlers(String beanName, Class<?> userClass) {
    try {
      for (Class<?> iface : ClassUtils.getAllInterfacesForClassAsSet(userClass)) {
        for (Method declared : ReflectionUtils.getDeclaredMethods(iface)) {
          warnIfInterfaceOnly(beanName, userClass, iface, declared);
        }
      }
    } catch (IllegalStateException e) {
      // This check runs for every bean, clew's or not, so an interface naming a class absent from
      // the classpath must never fail startup: skip the check for this bean. Spring's
      // ReflectionUtils reports the LinkageError as the cause of an IllegalStateException.
      if (!isUnresolvableClass(e)) {
        throw e;
      }
      LOG.debug(
          "Skipping the interface check of {}: its interfaces cannot be resolved", beanName, e);
    }
  }

  private static void warnIfInterfaceOnly(
      String beanName, Class<?> userClass, Class<?> iface, Method declared) {
    for (Class<? extends Annotation> annotation : HANDLER_ANNOTATIONS) {
      if (declared.isAnnotationPresent(annotation)
          && ClassUtils.getMostSpecificMethod(declared, userClass).getAnnotation(annotation)
              == null) {
        LOG.warn(
            "Bean '{}': {}.{} is annotated with @{}, but {} does not repeat it, so it is not"
                + " registered. Annotate the concrete method.",
            beanName,
            iface.getName(),
            declared.getName(),
            annotation.getSimpleName(),
            userClass.getName());
      }
    }
  }

  private static Class<?> userClass(Class<?> type) {
    return type == null ? null : ClassUtils.getUserClass(type);
  }

  /**
   * Whether the method carries a handler annotation, or {@code @ClewTask} or {@code @ClewApp},
   * which qualify a tool and must be caught on any other method.
   */
  private static boolean isHandler(Method method) {
    return method.isAnnotationPresent(ClewTask.class)
        || method.isAnnotationPresent(ClewApp.class)
        || HANDLER_ANNOTATIONS.stream().anyMatch(method::isAnnotationPresent);
  }

  /** The handler annotations {@code methods} carry, as {@code "@ClewTool"} or a list of them. */
  private static String annotationNames(List<Method> methods) {
    return HANDLER_ANNOTATIONS.stream()
        .filter(annotation -> methods.stream().anyMatch(m -> m.isAnnotationPresent(annotation)))
        .map(annotation -> "@" + annotation.getSimpleName())
        .collect(Collectors.joining(", "));
  }

  /**
   * The handler methods of {@code type}, in a stable order; also the methods {@link
   * ClewHandlerAotProcessor} registers hints for, so the image holds exactly what this scanner
   * finds.
   */
  static List<Method> handlerMethods(Class<?> type) {
    try {
      return MethodIntrospector.selectMethods(
              type, (MethodIntrospector.MetadataLookup<Method>) m -> isHandler(m) ? m : null)
          .keySet()
          .stream()
          .sorted(Comparator.comparing(Method::toGenericString))
          .toList();
    } catch (IllegalStateException e) {
      // A bean class whose method signatures name classes absent from the classpath cannot hold
      // handlers we could describe; skip it as Spring's own method scanners do. Spring's
      // ReflectionUtils reports the LinkageError as the cause of an IllegalStateException.
      if (!isUnresolvableClass(e)) {
        throw e;
      }
      LOG.debug("Skipping {}: its methods cannot be resolved", type.getName(), e);
      return List.of();
    }
  }

  /**
   * Returns whether {@code failure} wraps a class that cannot be linked, the cause that Spring's
   * reflection helpers wrap in an {@link IllegalStateException}.
   */
  private static boolean isUnresolvableClass(IllegalStateException failure) {
    return failure.getCause() instanceof LinkageError;
  }
}
