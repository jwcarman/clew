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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.jwcarman.clew.autoconfigure.Received.asReceived;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptTemplate;
import org.jwcarman.clew.api.prompt.ClewPromptTemplates;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.MissingNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewEngineAutoConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));
  private static final AtomicInteger ADVISED_CALLS = new AtomicInteger();
  private static final String SERVER_INFO_KEY = "io.modelcontextprotocol/serverInfo";
  private static final String ERROR_DETAILS = "/_meta/org.jwcarman.clew~1error/details";

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** A tool bean. */
  public static class Greeter {
    @ClewTool(description = "Says hello")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }
  }

  /** Another bean that declares a tool of the same name as {@link Greeter}. */
  public static class OtherGreeter {
    @ClewTool(name = "greet", description = "Hello")
    public String hello(@Schema(description = "The name") String name) {
      return "Hi, " + name;
    }
  }

  /** A tool whose input schema is read from a classpath resource. */
  public static class Registrar {
    @ClewTool(inputSchema = "schemas/register.json", description = "Register")
    public String register(
        @Schema(description = "The name") String name,
        @Schema(description = "The email") Optional<String> email) {
      return "Registered " + name + email.map(e -> " <" + e + ">").orElse("");
    }
  }

  /** A tool whose schema resource does not exist. */
  public static class LostSchema {
    @ClewTool(inputSchema = "schemas/absent.json", description = "Lost")
    public String lost(@Schema(description = "The name") String name) {
      return name;
    }
  }

  /** A tool whose schema resource lacks one of its parameters. */
  public static class PartialSchema {
    @ClewTool(inputSchema = "schemas/partial.json", description = "Partial")
    public String partial(
        @Schema(description = "The name") String name,
        @Schema(description = "The email") String email) {
      return name + email;
    }
  }

  /** A tool whose schema resource is not valid JSON. */
  public static class BrokenSchema {
    @ClewTool(inputSchema = "schemas/broken.json", description = "Broken")
    public String broken(@Schema(description = "The name") String name) {
      return name;
    }
  }

  /** A tool whose schema resource describes an array, not an object. */
  public static class ArraySchema {
    @ClewTool(inputSchema = "schemas/array.json", description = "Listed")
    public String listed(@Schema(description = "The name") String name) {
      return name;
    }
  }

  /** A total the output schema resource caps at 10. */
  public record Total(int total) {}

  /** A tool whose output schema is read from a classpath resource. */
  public static class TotalTool {
    @ClewTool(outputSchema = "schemas/output-total.json", description = "Total")
    public Total total(@Schema(description = "The total") int total) {
      return new Total(total);
    }
  }

  /** A total that marks its component required by hand, which the schema generator refuses. */
  public record OddTotal(
      @Schema(description = "The total", requiredMode = Schema.RequiredMode.REQUIRED) int total) {}

  /** A tool whose result type the generator refuses, rescued by its own output schema. */
  public static class OddTotalTool {
    @ClewTool(outputSchema = "schemas/output-total.json", description = "Odd total")
    public OddTotal oddTotal() {
      return new OddTotal(1);
    }
  }

  /** A tool whose output schema resource describes an array. */
  public static class NamesTool {
    @ClewTool(outputSchema = "schemas/array.json", description = "Names")
    public List<String> names() {
      return List.of("Ada");
    }
  }

  /** A tool whose output schema resource does not exist. */
  public static class LostOutputSchema {
    @ClewTool(outputSchema = "schemas/absent.json", description = "Lost")
    public Total lostOutput() {
      return new Total(1);
    }
  }

  /** A tool whose output schema resource is not valid JSON. */
  public static class BrokenOutputSchema {
    @ClewTool(outputSchema = "schemas/broken.json", description = "Broken")
    public Total brokenOutput() {
      return new Total(1);
    }
  }

  /** A tool whose output schema resource is a JSON array, not a schema object. */
  public static class RootArrayOutputSchema {
    @ClewTool(outputSchema = "schemas/root-array.json", description = "Root array")
    public Total rootArray() {
      return new Total(1);
    }
  }

  /** A text tool, which has no structured content to describe, with an output schema. */
  public static class TextOutputSchema {
    @ClewTool(outputSchema = "schemas/output-total.json", description = "Text")
    public String textOutput() {
      return "text";
    }
  }

  /** A shipping address, which cannot travel in a header. */
  public record Address(
      @Schema(description = "The street") String street,
      @Schema(description = "The city") String city) {}

  /** A tool that mirrors a record argument into a header, which fails startup. */
  public static class RecordHeader {
    @ClewTool(description = "Ship")
    public String ship(
        @Schema(description = "The address") @ClewParam(header = "Address") Address address) {
      return address.city();
    }
  }

  /** A tool that mirrors its region argument into the {@code Mcp-Param-Region} header. */
  public static class Router {
    @ClewTool(description = "Route")
    public String route(
        @Schema(description = "The region") @ClewParam(header = "Region") String region) {
      return "routed to " + region;
    }
  }

  /** A prompt bean. */
  public static class Reviewer {
    @ClewPrompt(description = "Reviews code")
    public String review(@Schema(description = "The code") String code) {
      return "Review: " + code;
    }
  }

  /** Another bean that declares a prompt of the same name as {@link Reviewer}. */
  public static class OtherReviewer {
    @ClewPrompt(name = "review", description = "Critique")
    public String critique(@Schema(description = "The code") String code) {
      return "Critique: " + code;
    }
  }

  /** A method that is both a tool and a prompt, which fails startup. */
  public static class ToolAndPrompt {
    @ClewTool(description = "Both")
    @ClewPrompt
    public String both() {
      return "both";
    }
  }

  /** Completes the {@code code} argument of {@link Reviewer}'s prompt, as a Duration under Boot. */
  public static class ReviewCompleter {
    @ClewCompletion(prompt = "review", argument = "code")
    public List<String> codes(String code) {
      return List.of("alpha", "beta", "gamma").stream().filter(c -> c.startsWith(code)).toList();
    }

    @ClewCompletion(resourceTemplate = "docs://{+path}", argument = "path")
    public List<String> paths(Duration path) {
      return List.of(path.toString());
    }
  }

  /** Another completer of the argument {@link ReviewCompleter} completes. */
  public static class OtherReviewCompleter {
    @ClewCompletion(prompt = "review", argument = "code")
    public List<String> moreCodes(String code) {
      return List.of(code);
    }
  }

  /** A completer of a prompt nothing declares. */
  public static class OrphanCompleter {
    @ClewCompletion(prompt = "missing", argument = "code")
    public List<String> codes(String code) {
      return List.of(code);
    }
  }

  /** A method that is both a prompt and a completer, which fails startup. */
  public static class PromptAndCompleter {
    @ClewPrompt(name = "self", description = "Both")
    @ClewCompletion(prompt = "self", argument = "code")
    public List<String> both(@Schema(description = "The code") String code) {
      return List.of(code);
    }
  }

  /** A resource bean. */
  public static class Readme {
    @ClewResource(uri = "docs://readme", description = "The read-me", mimeType = "text/markdown")
    public String readme() {
      return "# Read me";
    }
  }

  /** Another bean that declares a resource at the same URI as {@link Readme}. */
  public static class OtherReadme {
    @ClewResource(uri = "docs://readme", description = "Other")
    public String other() {
      return "# Other";
    }
  }

  /** A method that is both a tool and a resource, which fails startup. */
  public static class ToolAndResource {
    @ClewTool(description = "Both")
    @ClewResource(uri = "docs://both")
    public String both() {
      return "both";
    }
  }

  /** A resource template bean. */
  public static class Docs {
    @ClewResourceTemplate(
        uriTemplate = "docs://{+path}",
        mimeType = "text/markdown",
        description = "Doc")
    public String doc(@Schema(description = "The path") String path) {
      return "# " + path;
    }
  }

  /** A template that differs from {@link Docs}'s only in its variable name. */
  public static class OtherDocs {
    @ClewResourceTemplate(uriTemplate = "docs://{+page}", description = "Page")
    public String page(@Schema(description = "The page") String page) {
      return page;
    }
  }

  /** A method that is both a resource and a resource template, which fails startup. */
  public static class ResourceAndTemplate {
    @ClewResource(uri = "docs://both", description = "Both")
    @ClewResourceTemplate(uriTemplate = "docs://{id}")
    public String both(String id) {
      return id;
    }
  }

  /** An interface that carries the template annotation on its method only. */
  public interface AnnotatedTemplate {
    @ClewResourceTemplate(uriTemplate = "notes://{id}", description = "Note")
    String note(@Schema(description = "The id") String id);
  }

  /** Implements {@link AnnotatedTemplate} without repeating the annotation. */
  public static class UnannotatedTemplateImpl implements AnnotatedTemplate {
    @Override
    public String note(String id) {
      return id;
    }
  }

  /** An application value type with no string constructor or factory. */
  public record Point(double x, double y) {}

  /** The application's converter for {@link Point}, written as {@code "x,y"}. */
  static final class PointConverter implements Converter<String, Point> {
    @Override
    public Point convert(String source) {
      String[] parts = source.split(",", -1);
      if (parts.length != 2) {
        throw new IllegalArgumentException("Not a point");
      }
      return new Point(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]));
    }
  }

  /** A template and a prompt that take a {@link Point} and a Spring-only conversion. */
  public static class Plotter {
    @ClewResourceTemplate(uriTemplate = "plot://{point}", description = "Plot")
    public String plot(@Schema(description = "The point") Point point) {
      return "plotted " + point.x() + " " + point.y();
    }

    @ClewPrompt(description = "Describe")
    public String describe(
        @Schema(description = "The point") Point point,
        @Schema(description = "The within") Duration within) {
      return "point " + point.x() + " " + point.y() + " within " + within.toSeconds() + "s";
    }
  }

  /** A template whose variable is an int. */
  public static class Numbers {
    @ClewResourceTemplate(uriTemplate = "numbers://{n}", description = "Number")
    public String number(@Schema(description = "The n") int n) {
      return "n=" + n;
    }
  }

  /** A user template engine that upper-cases its text and ignores the values. */
  static final class UpperCaseTemplates implements ClewPromptTemplates {
    @Override
    public ClewPromptTemplate compile(String text) {
      String upper = text.toUpperCase(Locale.ROOT);
      return values -> upper;
    }

    @Override
    public ClewPromptTemplate load(String path) {
      return compile(path);
    }
  }

  /** Converts only strings, upper-casing them, to show a user converter replaces Spring's. */
  static final class ShoutingConverter implements StringConverter {
    @Override
    public boolean canConvert(Type target) {
      return target == String.class;
    }

    @Override
    public Object convert(String value, Type target) {
      return value.toUpperCase(Locale.ROOT);
    }
  }

  /** A resource bean whose URI is relative, which fails startup. */
  public static class RelativeResource {
    @ClewResource(uri = "readme", description = "Readme")
    public String readme() {
      return "relative";
    }
  }

  /** An interface that carries the resource annotation on its method only. */
  public interface AnnotatedResource {
    @ClewResource(uri = "docs://notes", description = "Notes")
    String notes();
  }

  /** Implements {@link AnnotatedResource} without repeating the annotation. */
  public static class UnannotatedResourceImpl implements AnnotatedResource {
    @Override
    public String notes() {
      return "notes";
    }
  }

  /** An interface that carries the prompt annotation on its method only. */
  public interface AnnotatedPrompt {
    @ClewPrompt(description = "Draft")
    String draft();
  }

  /** Implements {@link AnnotatedPrompt} without repeating the annotation. */
  public static class UnannotatedPromptImpl implements AnnotatedPrompt {
    @Override
    public String draft() {
      return "draft";
    }
  }

  /** The exception the translator tests throw. */
  static class Teapot extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  /** A tool that throws {@link Teapot}. */
  public static class Brewer {
    @ClewTool(description = "Brew")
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
    @ClewTool(description = "Run")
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

  /** A tool whose method is final, so a class-based proxy cannot intercept it. */
  public static class FinalGreeter {
    @ClewTool(description = "Hail")
    public final String hail(@Schema(description = "The name") String name) {
      return "Hail, " + name;
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CglibProxiedFinalGreeter {
    @Bean
    FinalGreeter finalGreeter() {
      ProxyFactory factory = new ProxyFactory(new FinalGreeter());
      factory.setProxyTargetClass(true);
      factory.addAdvice((MethodInterceptor) MethodInvocation::proceed);
      return (FinalGreeter) factory.getProxy();
    }
  }

  /** Produces a {@link Greeter}, whose tools a FactoryBean product cannot register. */
  public static class GreeterFactory implements FactoryBean<Greeter> {
    @Override
    public Greeter getObject() {
      return new Greeter();
    }

    @Override
    public Class<?> getObjectType() {
      return Greeter.class;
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
    static final ToolResultMapper MAPPER =
        new ToolResultMapper(
            JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build());

    @Bean
    ToolResultMapper toolResultMapper() {
      return MAPPER;
    }
  }

  /** A structured result with a camelCase component. */
  public record Person(String fullName) {}

  /** A tool with a camelCase argument and a structured result. */
  public static class People {
    @ClewTool(description = "Find")
    public Person find(@Schema(description = "The first name") String firstName) {
      return new Person(firstName + " Lovelace");
    }
  }

  /** A parcel with a camelCase component, so a naming strategy shows in every use of it. */
  public record Parcel(@Schema(description = "The tracking number") String trackingNumber) {}

  /** Error details or data with a camelCase component. */
  public record Problem(String errorCode) {}

  /** Tools that bind and return user values, and fail with user values. */
  public static class Shipper {
    @ClewTool(description = "Send")
    public Parcel send(@Schema(description = "The parcel") Parcel parcel) {
      return parcel;
    }

    @ClewTool(description = "Refuse")
    public String refuse() {
      throw new ClewToolException(ToolError.of("refused").withDetails(new Problem("too_heavy")));
    }

    @ClewTool(description = "Reject")
    public String reject() {
      throw new ClewProtocolException(
          ProtocolError.invalidParams("rejected").withData(new Problem("no_route")));
    }
  }

  /** An interface that carries the annotation on its method only. */
  public interface Annotated {
    @ClewTool(description = "Ping")
    String ping();
  }

  /** Implements {@link Annotated} without repeating the annotation. */
  public static class UnannotatedImpl implements Annotated {
    @Override
    public String ping() {
      return "pong";
    }
  }

  /** Declares an annotated tool for subclasses. */
  public static class Base {
    @ClewTool(description = "Inherited")
    public String inherited() {
      return "from base";
    }
  }

  /** Inherits a tool without declaring one. */
  public static class Derived extends Base {}

  /** Handlers whose titles and descriptions hold placeholders. */
  public static class Placeholders {
    @ClewTool(title = "Weather in ${clew.test.city}", description = "Looks up ${clew.test.city}")
    public String weather(@Schema(description = "A city such as ${clew.test.city}") String city) {
      return city;
    }

    @ClewPrompt(title = "Tour of ${clew.test.city}", description = "Plans ${clew.test.city}")
    public String tour(@Schema(description = "Days in ${clew.test.city}") String days) {
      return days;
    }

    @ClewResource(
        uri = "file:///city",
        title = "Map of ${clew.test.city}",
        description = "Draws ${clew.test.city}")
    public String map() {
      return "";
    }

    @ClewResourceTemplate(
        uriTemplate = "city://{id}",
        title = "Guide to ${clew.test.city}",
        description = "Describes ${clew.test.city}")
    public String guide(@Schema(description = "The id") String id) {
      return id;
    }
  }

  /** A tool name that looks like a placeholder. */
  public static class PlaceholderName {
    @ClewTool(name = "${x}", description = "Named")
    public String named() {
      return "";
    }
  }

  /** A resource URI that looks like a placeholder. */
  public static class PlaceholderUri {
    @ClewResource(uri = "file:///${x}", description = "Addressed")
    public String addressed() {
      return "";
    }
  }

  /** A header name that looks like a placeholder. */
  public static class PlaceholderHeader {
    @ClewTool(description = "Routed")
    public String routed(
        @Schema(description = "The region") @ClewParam(header = "${x}") String region) {
      return region;
    }
  }

  /** A resource URI template that looks like a placeholder. */
  public static class PlaceholderUriTemplate {
    @ClewResourceTemplate(uriTemplate = "files://${x}/{name}", description = "File")
    public String file(@Schema(description = "The name") String name) {
      return name;
    }
  }

  /** A description with a placeholder nothing defines. */
  public static class Unresolvable {
    @ClewTool(description = "Looks up ${clew.test.missing}")
    public String lookup() {
      return "";
    }
  }

  /** A description that escapes its placeholder. */
  public static class Escaped {
    @ClewTool(description = "Writes \\${clew.test.city} literally")
    public String write() {
      return "";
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

  /** Collects what the engine sends. */
  private static final class CapturingSink implements ResponseSink {
    private final List<JsonRpcResponse> responses = new ArrayList<>();

    @Override
    public void notify(JsonRpcNotification n) {
      // only final responses are looked at
    }

    @Override
    public void respond(JsonRpcResponse r) {
      responses.add(r);
    }

    JsonRpcResponse only() {
      assertThat(responses).hasSize(1);
      return responses.get(0);
    }
  }

  private static JsonRpcResponse send(
      AssertableApplicationContext context, String method, String params) {
    CapturingSink sink = new CapturingSink();
    JsonNode id = JsonNodeFactory.instance.numberNode(1);
    context
        .getBean(ClewEngine.class)
        .handle(new JsonRpcRequest(id, method, JSON.readTree(params)), CTX, sink);
    return sink.only();
  }

  private static JsonNode serverInfoOf(JsonRpcResponse response) {
    return switch (response) {
      case JsonRpcResult result -> result.result().path("_meta").path(SERVER_INFO_KEY);
      case JsonRpcError error ->
          error.data() == null
              ? MissingNode.getInstance()
              : error.data().path("_meta").path(SERVER_INFO_KEY);
    };
  }

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  /** Every message in {@code failure}'s cause chain, one per line. */
  private static String messages(Throwable failure) {
    StringBuilder messages = new StringBuilder();
    for (Throwable current = failure; current != null; current = current.getCause()) {
      messages.append(current.getMessage()).append('\n');
    }
    return messages.toString();
  }

  private static JsonNode call(AssertableApplicationContext context, String method, String params) {
    return asReceived(
        context
            .getBean(MethodRegistry.class)
            .find(method)
            .orElseThrow(() -> new AssertionError("No handler for " + method))
            .handle(JSON.readTree(params), CTX, new NoSink()));
  }

  private static JsonNode callTool(
      AssertableApplicationContext context, String name, String arguments) {
    return call(
        context, "tools/call", "{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}");
  }

  /** The {@code tools/list} entry of the tool {@code name}. */
  private static JsonNode tool(AssertableApplicationContext context, String name) {
    for (JsonNode tool : call(context, "tools/list", "{}").get("tools")) {
      if (tool.get("name").asString().equals(name)) {
        return tool;
      }
    }
    throw new AssertionError("No tool " + name);
  }

  private static JsonNode serverInfo(AssertableApplicationContext context) {
    return call(context, "server/discover", "{}")
        .get("_meta")
        .get("io.modelcontextprotocol/serverInfo");
  }

  /** Runs {@code runner}, which must start, and returns what the scanner logged at WARN. */
  private static List<ILoggingEvent> scannerWarnings(
      ApplicationContextRunner runner, ContextConsumer<AssertableApplicationContext> check) {
    Logger scanner = (Logger) LoggerFactory.getLogger(ClewHandlerScanner.class);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    boolean additive = scanner.isAdditive();
    scanner.setAdditive(false);
    logs.start();
    scanner.addAppender(logs);
    try {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        check.accept(context);
      });
    } finally {
      scanner.detachAppender(logs);
      scanner.setAdditive(additive);
      logs.stop();
    }
    return logs.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
  }

  @BeforeEach
  void reset_counters() {
    ADVISED_CALLS.set(0);
  }

  @Nested
  class ServerInfo {

    private static final String LIST_TOOLS = "tools/list";

    @Test
    void every_result_carries_server_info() {
      runner
          .withBean(Greeter.class)
          .withPropertyValues("clew.server.name=orders", "clew.server.version=2.1.0")
          .run(context -> {
            JsonNode info = serverInfoOf(send(context, LIST_TOOLS, "{}"));
            assertThat(info.get("name").asString()).isEqualTo("orders");
            assertThat(info.get("version").asString()).isEqualTo("2.1.0");
            assertThat(serverInfoOf(send(context, "server/discover", "{}"))).isEqualTo(info);
          });
    }

    @Test
    void errors_carry_server_info() {
      runner.run(context -> {
        JsonRpcResponse response = send(context, "no/such/method", "{}");
        assertThat(response).isInstanceOf(JsonRpcError.class);
        assertThat(serverInfoOf(response).get("name").asString()).isEqualTo("clew-server");
      });
    }

    @Test
    void include_server_info_false_omits_it() {
      runner
          .withBean(Greeter.class)
          .withPropertyValues("clew.server.include-server-info=false")
          .run(context -> {
            assertThat(serverInfoOf(send(context, LIST_TOOLS, "{}")).isMissingNode()).isTrue();
            assertThat(serverInfoOf(send(context, "no/such/method", "{}")).isMissingNode())
                .isTrue();
          });
    }

    @Test
    void version_falls_back_in_order() {
      Properties build = new Properties();
      build.setProperty("version", "3.4.5");
      BuildProperties buildProperties = new BuildProperties(build);

      runner.run(
          context -> assertThat(versionOf(context)).as("nothing configured").isEqualTo("0.0.0"));
      runner
          .withBean(BuildProperties.class, () -> buildProperties)
          .run(context -> assertThat(versionOf(context)).as("build-info").isEqualTo("3.4.5"));
      runner
          .withBean(BuildProperties.class, () -> buildProperties)
          .withPropertyValues("clew.server.version=9.9.9")
          .run(context -> assertThat(versionOf(context)).as("property").isEqualTo("9.9.9"));
    }

    @Test
    void a_build_info_without_a_version_falls_through_to_the_default() {
      runner
          .withBean(BuildProperties.class, () -> new BuildProperties(new Properties()))
          .run(context -> assertThat(versionOf(context)).isEqualTo("0.0.0"));
    }

    private static String versionOf(AssertableApplicationContext context) {
      return serverInfoOf(send(context, "server/discover", "{}")).get("version").asString();
    }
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
        assertThat(context).hasSingleBean(HandlerFailures.class);
        assertThat(context).hasSingleBean(PromptRegistry.class);
        assertThat(context).hasSingleBean(ResourceRegistry.class);
        assertThat(context).hasSingleBean(CompletionRegistry.class);
        assertThat(context).hasSingleBean(StringConverter.class);
        assertThat(context).hasSingleBean(ClewPromptTemplates.class);
        assertThat(context).hasSingleBean(ClewEngine.class);
        MethodRegistry methods = context.getBean(MethodRegistry.class);
        assertThat(methods.find("server/discover")).isPresent();
        // A primitive's methods exist only when it has an entry.
        assertThat(methods.find("tools/list")).isEmpty();
        assertThat(methods.find("tools/call")).isEmpty();
        assertThat(methods.find("prompts/list")).isEmpty();
        assertThat(methods.find("prompts/get")).isEmpty();
        assertThat(methods.find("resources/list")).isEmpty();
        assertThat(methods.find("resources/read")).isEmpty();
        assertThat(methods.find("resources/templates/list")).isEmpty();
        assertThat(methods.find("completion/complete")).isEmpty();
        assertThat(call(context, "server/discover", "{}").get("capabilities").has("completions"))
            .isFalse();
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
    void instructions_are_sent_in_discover() {
      runner
          .withPropertyValues("clew.server.instructions=Prefer the search tool for lookups.")
          .run(context ->
              assertThat(call(context, "server/discover", "{}").get("instructions").asString())
                  .isEqualTo("Prefer the search tool for lookups."));
    }

    @Test
    void no_instructions_by_default() {
      runner.run(context ->
          assertThat(call(context, "server/discover", "{}").has("instructions")).isFalse());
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
    void arguments_that_break_the_input_schema_are_answered_with_the_violations() {
      runner
          .withBean(Greeter.class)
          .run(context -> {
            JsonNode result = callTool(context, "greet", "{\"name\":7}");

            assertThat(result.get("isError").asBoolean()).isTrue();
            assertThat(result.at("/content/0/text").asString())
                .isEqualTo("/name: integer found, string expected");
            assertThat(context.getBean(ToolResultMapper.class).validatesOutput()).isFalse();
          });
    }

    @Test
    void validate_input_false_lets_binding_decide() {
      runner
          .withBean(Greeter.class)
          .withPropertyValues("clew.tools.validate-input=false", "clew.tools.validate-output=true")
          .run(context -> {
            JsonNode result = callTool(context, "greet", "{\"name\":7}");

            assertThat(result.at("/content/0/text").asString()).isEqualTo("Hello, 7");
            assertThat(context.getBean(ToolResultMapper.class).validatesOutput()).isTrue();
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
    void discovers_clew_prompt_beans() {
      runner
          .withBean(Reviewer.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(PromptRegistry.class).find("review")).isPresent();

            JsonNode listed = call(context, "prompts/list", "{}").get("prompts");
            assertThat(listed).hasSize(1);
            assertThat(listed.get(0).get("name").asString()).isEqualTo("review");

            JsonNode result =
                call(
                    context,
                    "prompts/get",
                    "{\"name\":\"review\",\"arguments\":{\"code\":\"x = 1\"}}");
            assertThat(result.get("description").asString()).isEqualTo("Reviews code");
            assertThat(result.get("messages").get(0).get("content").get("text").asString())
                .isEqualTo("Review: x = 1");
            assertThat(call(context, "server/discover", "{}").get("capabilities").has("prompts"))
                .isTrue();
            assertThat(context.getBean(MethodRegistry.class).find("tools/list")).isEmpty();
          });
    }

    @Test
    void tools_and_prompts_on_one_bean_are_both_registered() {
      runner
          .withBean(Greeter.class)
          .withBean(Reviewer.class)
          .run(context -> {
            JsonNode capabilities = call(context, "server/discover", "{}").get("capabilities");
            assertThat(capabilities.has("tools")).isTrue();
            assertThat(capabilities.has("prompts")).isTrue();
          });
    }

    @Test
    void a_method_with_two_handler_annotations_fails_startup_naming_them() {
      runner
          .withBean("twoFaced", ToolAndPrompt.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("twoFaced")
                .contains(ToolAndPrompt.class.getName() + ".both")
                .contains("@ClewTool, @ClewPrompt");
          });
    }

    @Test
    void discovers_clew_resource_beans() {
      runner
          .withBean(Readme.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ResourceRegistry.class).find("docs://readme")).isPresent();

            JsonNode listed = call(context, "resources/list", "{}").get("resources");
            assertThat(listed).hasSize(1);
            assertThat(listed.get(0).get("uri").asString()).isEqualTo("docs://readme");
            assertThat(listed.get(0).get("name").asString()).isEqualTo("readme");
            assertThat(listed.get(0).get("description").asString()).isEqualTo("The read-me");

            JsonNode contents =
                call(context, "resources/read", "{\"uri\":\"docs://readme\"}")
                    .get("contents")
                    .get(0);
            assertThat(contents.get("text").asString()).isEqualTo("# Read me");
            assertThat(contents.get("mimeType").asString()).isEqualTo("text/markdown");
            JsonNode capabilities = call(context, "server/discover", "{}").get("capabilities");
            assertThat(capabilities.get("resources")).hasToString("{\"listChanged\":false}");
            assertThat(capabilities.has("tools")).isFalse();
            assertThat(capabilities.has("prompts")).isFalse();
          });
    }

    @Test
    void discovers_clew_resource_template_beans() {
      runner
          .withBean(Docs.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ResourceRegistry.class).templates()).hasSize(1);

            JsonNode listed =
                call(context, "resources/templates/list", "{}").get("resourceTemplates");
            assertThat(listed).hasSize(1);
            assertThat(listed.get(0).get("uriTemplate").asString()).isEqualTo("docs://{+path}");
            assertThat(listed.get(0).get("name").asString()).isEqualTo("doc");
            assertThat(call(context, "resources/list", "{}").get("resources")).isEmpty();

            JsonNode contents =
                call(context, "resources/read", "{\"uri\":\"docs://guides/intro.md\"}")
                    .get("contents")
                    .get(0);
            assertThat(contents.get("uri").asString()).isEqualTo("docs://guides/intro.md");
            assertThat(contents.get("text").asString()).isEqualTo("# guides/intro.md");
            assertThat(contents.get("mimeType").asString()).isEqualTo("text/markdown");
            assertThat(call(context, "server/discover", "{}").get("capabilities").has("resources"))
                .isTrue();
          });
    }

    @Test
    void templates_that_differ_only_in_variable_names_fail_startup_naming_both() {
      runner
          .withBean(Docs.class)
          .withBean(OtherDocs.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("docs://{+path}")
                .contains("docs://{+page}")
                .contains("differ only in their variable names")
                .contains("Resource template method " + Docs.class.getName() + ".doc")
                .contains("Resource template method " + OtherDocs.class.getName() + ".page");
          });
    }

    @Test
    void a_method_that_is_a_resource_and_a_template_fails_startup_naming_them() {
      runner
          .withBean("twoFaced", ResourceAndTemplate.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("twoFaced")
                .contains("@ClewResource, @ClewResourceTemplate");
          });
    }

    @Test
    void duplicate_resource_uri_fails_naming_both_methods() {
      runner
          .withBean(Readme.class)
          .withBean(OtherReadme.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("Duplicate resource URI 'docs://readme'")
                .contains("Resource method " + Readme.class.getName() + ".readme")
                .contains("Resource method " + OtherReadme.class.getName() + ".other");
          });
    }

    @Test
    void a_method_that_is_a_tool_and_a_resource_fails_startup_naming_them() {
      runner
          .withBean("twoFaced", ToolAndResource.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("twoFaced")
                .contains(ToolAndResource.class.getName() + ".both")
                .contains("@ClewTool, @ClewResource");
          });
    }

    @Test
    void a_relative_resource_uri_fails_startup() {
      runner
          .withBean(RelativeResource.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains(RelativeResource.class.getName() + ".readme")
                .contains("absolute URI");
          });
    }

    @Test
    void discovers_clew_completion_beans_after_their_prompts_and_templates() {
      runner
          .withBean(ReviewCompleter.class)
          .withBean(Reviewer.class)
          .withBean(Docs.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CompletionRegistry.class).isEmpty()).isFalse();

            JsonNode completion =
                call(
                        context,
                        "completion/complete",
                        "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"review\"},"
                            + "\"argument\":{\"name\":\"code\",\"value\":\"al\"}}")
                    .get("completion");
            assertThat(completion.get("values")).hasToString("[\"alpha\"]");
            // Spring's conversion reaches a completer's argument: "10s" is a Boot-only format.
            JsonNode paths =
                call(
                        context,
                        "completion/complete",
                        "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"docs://{+path}\"},"
                            + "\"argument\":{\"name\":\"path\",\"value\":\"10s\"}}")
                    .get("completion");
            assertThat(paths.get("values")).hasToString("[\"PT10S\"]");
            assertThat(
                    call(context, "server/discover", "{}").get("capabilities").get("completions"))
                .isEmpty();
          });
    }

    @Test
    void duplicate_completers_fail_startup_naming_both_methods() {
      runner
          .withBean(Reviewer.class)
          .withBean(ReviewCompleter.class)
          .withBean(OtherReviewCompleter.class)
          .withBean(Docs.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("both complete argument 'code' of prompt 'review'")
                .contains("Completion method " + ReviewCompleter.class.getName() + ".codes")
                .contains(
                    "Completion method " + OtherReviewCompleter.class.getName() + ".moreCodes");
          });
    }

    @Test
    void a_completer_of_an_unknown_prompt_fails_startup() {
      runner
          .withBean(OrphanCompleter.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains(OrphanCompleter.class.getName() + ".codes")
                .contains("prompt 'missing', which does not exist");
          });
    }

    @Test
    void a_method_that_is_a_prompt_and_a_completer_fails_startup_naming_them() {
      runner
          .withBean("twoFaced", PromptAndCompleter.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("twoFaced")
                .contains("@ClewPrompt, @ClewCompletion");
          });
    }

    @Test
    void duplicate_prompt_name_fails_naming_both_methods() {
      runner
          .withBean(Reviewer.class)
          .withBean(OtherReviewer.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("Duplicate prompt name 'review'")
                .contains("Prompt method " + Reviewer.class.getName() + ".review")
                .contains("Prompt method " + OtherReviewer.class.getName() + ".critique");
          });
    }

    @Test
    void duplicate_tool_name_fails_startup_naming_both_methods() {
      runner
          .withBean(Greeter.class)
          .withBean(OtherGreeter.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("Duplicate tool name 'greet'")
                .contains("Tool method " + Greeter.class.getName() + ".greet")
                .contains("Tool method " + OtherGreeter.class.getName() + ".hello");
          });
    }
  }

  @Nested
  class Tool_schemas {

    @Test
    void input_schema_resource_replaces_the_generated_schema() {
      runner
          .withBean(Registrar.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode tool = call(context, "tools/list", "{}").get("tools").get(0);
            assertThat(tool.get("inputSchema"))
                .isEqualTo(
                    JSON.readTree(
                        new ClassPathResource("schemas/register.json").getContentAsByteArray()));

            JsonNode result = callTool(context, "register", "{\"name\":\"Ada\"}");
            assertThat(result.at("/content/0/text").asString()).isEqualTo("Registered Ada");
          });
    }

    @Test
    void missing_schema_resource_fails_startup() {
      runner
          .withBean(LostSchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'lost'")
                .contains(LostSchema.class.getName() + ".lost")
                .contains("schemas/absent.json")
                .contains("not found");
          });
    }

    @Test
    void schema_without_a_parameter_fails_startup() {
      runner
          .withBean(PartialSchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'partial'")
                .contains("schemas/partial.json")
                .contains("'email'");
          });
    }

    @Test
    void a_schema_that_is_not_json_fails_startup() {
      runner
          .withBean(BrokenSchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'broken'")
                .contains("schemas/broken.json")
                .contains("not valid JSON");
          });
    }

    @Test
    void a_schema_that_is_not_an_object_schema_fails_startup() {
      runner
          .withBean(ArraySchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'listed'")
                .contains("schemas/array.json")
                .contains("\"type\": \"object\"");
          });
    }

    @Test
    void output_schema_resource_replaces_the_generated_schema_and_is_validated() {
      runner
          .withBean(TotalTool.class)
          .withPropertyValues("clew.tools.validate-output=true")
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode tool = call(context, "tools/list", "{}").get("tools").get(0);
            assertThat(tool.get("outputSchema"))
                .isEqualTo(
                    JSON.readTree(
                        new ClassPathResource("schemas/output-total.json")
                            .getContentAsByteArray()));

            JsonNode fine = callTool(context, "total", "{\"total\":3}");
            JsonNode broken = callTool(context, "total", "{\"total\":99}");
            assertThat(fine.at("/structuredContent/total").asInt()).isEqualTo(3);
            assertThat(broken.get("isError").asBoolean()).isTrue();
          });
    }

    @Test
    void an_output_schema_rescues_a_result_type_the_generator_refuses() {
      runner
          .withBean(OddTotalTool.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode tool = call(context, "tools/list", "{}").get("tools").get(0);
            assertThat(tool.get("outputSchema"))
                .isEqualTo(
                    JSON.readTree(
                        new ClassPathResource("schemas/output-total.json")
                            .getContentAsByteArray()));
          });
    }

    @Test
    void an_output_schema_may_describe_an_array() {
      runner
          .withBean(NamesTool.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode tool = call(context, "tools/list", "{}").get("tools").get(0);
            assertThat(tool.at("/outputSchema/type").asString()).isEqualTo("array");
          });
    }

    @Test
    void missing_output_schema_resource_fails_startup() {
      runner
          .withBean(LostOutputSchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'lost_output'")
                .contains("output schema resource 'schemas/absent.json'")
                .contains("not found");
          });
    }

    @Test
    void an_output_schema_that_is_not_json_fails_startup() {
      runner
          .withBean(BrokenOutputSchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'broken_output'")
                .contains("schemas/broken.json")
                .contains("not valid JSON");
          });
    }

    @Test
    void an_output_schema_that_is_not_a_json_object_fails_startup() {
      runner
          .withBean(RootArrayOutputSchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'root_array'")
                .contains("schemas/root-array.json")
                .contains("must hold a JSON object, a JSON Schema");
          });
    }

    @Test
    void an_output_schema_on_a_tool_without_structured_content_fails_startup() {
      runner
          .withBean(TextOutputSchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'text_output'")
                .contains("no structured content");
          });
    }

    @Test
    void header_on_a_record_parameter_fails_startup() {
      runner
          .withBean(RecordHeader.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains(RecordHeader.class.getName() + ".ship")
                .contains("'address'")
                .contains("string, integer or boolean");
          });
    }

    @Test
    void a_header_argument_is_advertised_and_checked_against_its_header() {
      runner
          .withBean(Router.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode tool = call(context, "tools/list", "{}").get("tools").get(0);
            assertThat(tool.at("/inputSchema/properties/region/x-mcp-header").asString())
                .isEqualTo("Region");
            MethodHandler toolsCall =
                context.getBean(MethodRegistry.class).find("tools/call").orElseThrow();
            JsonNode params =
                JSON.readTree("{\"name\":\"route\",\"arguments\":{\"region\":\"eu\"}}");

            JsonNode result =
                toolsCall.handle(
                    params, CTX.withParamHeaders(Map.of("region", "eu")), new NoSink());

            assertThat(result.at("/content/0/text").asString()).isEqualTo("routed to eu");
            assertThatThrownBy(() -> toolsCall.handle(params, CTX, new NoSink()))
                .isInstanceOfSatisfying(
                    JsonRpcException.ProtocolError.class,
                    e -> assertThat(e.code()).isEqualTo(-32020));
          });
    }
  }

  @Nested
  class String_conversion {

    @Test
    void a_converter_bean_reaches_a_template_variable_and_a_prompt_argument() {
      runner
          .withBean(PointConverter.class)
          .withBean(Plotter.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode contents =
                call(context, "resources/read", "{\"uri\":\"plot://1.5,2.5\"}")
                    .get("contents")
                    .get(0);
            assertThat(contents.get("text").asString()).isEqualTo("plotted 1.5 2.5");

            JsonNode prompt =
                call(
                    context,
                    "prompts/get",
                    "{\"name\":\"describe\",\"arguments\":"
                        + "{\"point\":\"3,4\",\"within\":\"10s\"}}");
            assertThat(prompt.get("messages").get(0).get("content").get("text").asString())
                .isEqualTo("point 3.0 4.0 within 10s");
          });
    }

    @Test
    void without_a_converter_an_unconvertible_type_fails_startup_naming_the_parameter() {
      runner
          .withBean(Plotter.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains(Plotter.class.getName())
                .contains("'point'")
                .contains(Point.class.getName());
          });
    }

    @Test
    void a_value_that_fails_conversion_is_invalid_params_naming_the_variable() {
      runner
          .withBean(PointConverter.class)
          .withBean(Plotter.class)
          .withBean(Numbers.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThatThrownBy(() -> call(context, "resources/read", "{\"uri\":\"numbers://x\"}"))
                .isInstanceOf(JsonRpcException.InvalidParams.class)
                .hasMessage("Invalid value for argument 'n'");
            assertThatThrownBy(
                    () -> call(context, "resources/read", "{\"uri\":\"plot://nowhere\"}"))
                .isInstanceOf(JsonRpcException.InvalidParams.class)
                .hasMessage("Invalid value for argument 'point'");
          });
    }
  }

  @Nested
  class Overriding {

    @Test
    void a_user_string_converter_replaces_the_default() {
      StringConverter shouting = new ShoutingConverter();
      runner
          .withBean(StringConverter.class, () -> shouting)
          .withBean(Docs.class)
          .run(context -> {
            assertThat(context).hasSingleBean(StringConverter.class);
            assertThat(context.getBean(StringConverter.class)).isSameAs(shouting);
            JsonNode contents =
                call(context, "resources/read", "{\"uri\":\"docs://intro\"}")
                    .get("contents")
                    .get(0);
            assertThat(contents.get("text").asString()).isEqualTo("# INTRO");
          });
    }

    @Test
    void a_user_tool_registry_replaces_the_default_and_receives_the_scanned_tools() {
      ToolRegistry registry = new ToolRegistry();
      runner
          .withBean(ToolRegistry.class, () -> registry)
          .withBean(People.class)
          .run(context -> {
            assertThat(context).hasSingleBean(ToolRegistry.class);
            assertThat(registry.find("find")).isPresent();
          });
    }

    @Test
    void a_user_exception_translators_bean_replaces_the_default() {
      ExceptionTranslators translators =
          new ExceptionTranslators(
              List.of(ClewExceptionTranslator.of(Teapot.class, e -> ToolError.of("user"))));
      runner
          .withBean(ExceptionTranslators.class, () -> translators)
          .withBean(Brewer.class)
          .run(context -> {
            assertThat(context).hasSingleBean(ExceptionTranslators.class);
            assertThat(context.getBean(ExceptionTranslators.class)).isSameAs(translators);
            assertThat(callTool(context, "brew", "{}").toString()).contains("user");
          });
    }

    @Test
    void the_default_prompt_templates_render_spring_placeholders() {
      runner.run(context -> {
        ClewPromptTemplate template =
            context.getBean(ClewPromptTemplates.class).compile("Hello, ${name}!");
        assertThat(template.render(Map.of("name", "Ada"))).isEqualTo("Hello, Ada!");
      });
    }

    @Test
    void the_default_prompt_templates_load_through_the_application_class_loader() {
      runner.run(context -> {
        ClewPromptTemplates templates = context.getBean(ClewPromptTemplates.class);
        assertThat(templates.load("prompts/greeting.txt").render(Map.of("name", "Ada")))
            .startsWith("Gr");
      });
      runner
          .withClassLoader(new FilteredClassLoader(new ClassPathResource("prompts/greeting.txt")))
          .run(context -> {
            ClewPromptTemplates templates = context.getBean(ClewPromptTemplates.class);
            assertThatThrownBy(() -> templates.load("prompts/greeting.txt"))
                .isExactlyInstanceOf(IllegalArgumentException.class);
          });
    }

    @Test
    void a_user_prompt_templates_bean_replaces_the_default() {
      ClewPromptTemplates user = new UpperCaseTemplates();
      runner
          .withBean(ClewPromptTemplates.class, () -> user)
          .run(context -> {
            assertThat(context).hasSingleBean(ClewPromptTemplates.class);
            assertThat(context.getBean(ClewPromptTemplates.class)).isSameAs(user);
          });
    }

    @Test
    void an_internal_type_is_not_an_override_seam() {
      runner
          .withUserConfiguration(CustomMapper.class)
          .withBean(People.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .rootCause()
                .isInstanceOf(NoUniqueBeanDefinitionException.class);
          });
    }
  }

  @Nested
  class Application_mapper {

    private final JsonMapper snakeCase =
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

    @Test
    void the_application_mapper_binds_arguments_results_and_schema() {
      runner
          .withBean(JsonMapper.class, () -> snakeCase)
          .withBean(Shipper.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).getBeans(JsonMapper.class).hasSize(1);
            assertThat(context.getBean(JsonMapper.class)).isSameAs(snakeCase);
            JsonNode send = tool(context, "send");
            assertThat(send.at("/inputSchema/properties/parcel/properties").propertyNames())
                .containsExactly("tracking_number");
            assertThat(send.at("/outputSchema/properties").propertyNames())
                .containsExactly("tracking_number");

            JsonNode result =
                callTool(context, "send", "{\"parcel\":{\"tracking_number\":\"1Z999\"}}");

            assertThat(result.at("/structuredContent/tracking_number").asString())
                .isEqualTo("1Z999");
            assertThat(callTool(context, "refuse", "{}").at(ERROR_DETAILS).has("error_code"))
                .isTrue();
            assertThatThrownBy(() -> callTool(context, "reject", "{}"))
                .isInstanceOfSatisfying(
                    JsonRpcException.ProtocolError.class,
                    e -> assertThat(e.data().has("error_code")).isTrue());
          });
    }

    @Test
    void wire_format_ignores_the_application_mapper() {
      JsonMapper hostile =
          JsonMapper.builder()
              .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
              .enable(SerializationFeature.WRAP_ROOT_VALUE)
              .activateDefaultTyping(
                  BasicPolymorphicTypeValidator.builder().allowIfBaseType(Object.class).build(),
                  DefaultTyping.NON_FINAL)
              .build();
      runner
          .withBean(JsonMapper.class, () -> hostile)
          .withBean(Shipper.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonRpcCodec codec = context.getBean(JsonRpcCodec.class);
            JsonNode id = JsonNodeFactory.instance.numberNode(1);

            JsonNode list = codec.write(new JsonRpcResult(id, call(context, "tools/list", "{}")));
            JsonNode discover =
                codec.write(new JsonRpcResult(id, call(context, "server/discover", "{}")));
            JsonNode called =
                codec.write(
                    new JsonRpcResult(
                        id,
                        callTool(context, "send", "{\"parcel\":{\"tracking_number\":\"1Z999\"}}")));

            JsonNode send =
                list.at("/result/tools")
                    .valueStream()
                    .filter(tool -> tool.get("name").asString().equals("send"))
                    .findFirst()
                    .orElseThrow();
            assertThat(list.get("jsonrpc").asString()).isEqualTo("2.0");
            assertThat(send.has("inputSchema")).isTrue();
            assertThat(send.has("outputSchema")).isTrue();
            assertThat(list.at("/result").has("resultType")).isTrue();
            assertThat(list.at("/result").has("result_type")).isFalse();
            assertThat(discover.at("/result").has("supportedVersions")).isTrue();
            assertThat(discover.at("/result").has("supported_versions")).isFalse();
            assertThat(callTool(context, "refuse", "{}").has("isError")).isTrue();
            assertThat(called.get("result").propertyNames())
                .contains("structuredContent", "resultType", "content")
                .doesNotContain("structured_content", "result_type");
            assertThat(called.at("/result/content/0/type").asString()).isEqualTo("text");
            // The text block holds exactly the JSON of structuredContent, whatever the mapper's
            // document-level features.
            assertThat(JSON.readTree(called.at("/result/content/0/text").asString()))
                .isEqualTo(called.at("/result/structuredContent"));
          });
    }

    @Test
    void two_application_mappers_without_a_primary_fail_startup() {
      runner
          .withBean("firstMapper", JsonMapper.class, () -> JsonMapper.builder().build())
          .withBean("secondMapper", JsonMapper.class, () -> JsonMapper.builder().build())
          .withBean(Shipper.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .rootCause()
                .isInstanceOf(NoUniqueBeanDefinitionException.class);
          });
    }

    @Test
    void without_an_application_mapper_a_default_mapper_binds() {
      runner
          .withBean(Shipper.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(JsonMapper.class);
            assertThat(
                    tool(context, "send")
                        .at("/inputSchema/properties/parcel/properties")
                        .propertyNames())
                .containsExactly("trackingNumber");

            JsonNode result =
                callTool(context, "send", "{\"parcel\":{\"trackingNumber\":\"1Z999\"}}");

            assertThat(result.at("/structuredContent/trackingNumber").asString())
                .isEqualTo("1Z999");
            assertThat(callTool(context, "refuse", "{}").at(ERROR_DETAILS).has("errorCode"))
                .isTrue();
          });
    }
  }

  @Nested
  class Laziness {

    @Test
    void tools_are_discovered_and_callable_under_global_lazy_initialization() {
      runner
          .withInitializer(context ->
              context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
          .withBean(Greeter.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(MethodRegistry.class).find("tools/call")).isPresent();
            JsonNode result = callTool(context, "greet", "{\"name\":\"Ada\"}");
            assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("Hello, Ada");
          });
    }
  }

  @Nested
  class Annotation_lookup {

    @Test
    void an_annotation_on_an_interface_method_only_is_not_registered_and_is_warned_about() {
      Logger scanner = (Logger) LoggerFactory.getLogger(ClewHandlerScanner.class);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      boolean additive = scanner.isAdditive();
      scanner.setAdditive(false);
      logs.start();
      scanner.addAppender(logs);
      try {
        runner
            .withBean("impl", UnannotatedImpl.class)
            .run(context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(ToolRegistry.class).find("ping")).isEmpty();
            });
      } finally {
        scanner.detachAppender(logs);
        scanner.setAdditive(additive);
        logs.stop();
      }

      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                .contains("impl")
                .contains("Annotated")
                .contains("ping")
                .contains("concrete");
          });
    }

    @Test
    void a_prompt_annotation_on_an_interface_method_only_is_warned_about() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean("promptImpl", UnannotatedPromptImpl.class),
              context -> assertThat(context.getBean(PromptRegistry.class).all()).isEmpty());

      assertThat(warnings)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("promptImpl")
                  .contains("@ClewPrompt")
                  .contains("draft")
                  .contains("concrete"));
    }

    @Test
    void a_resource_annotation_on_an_interface_method_only_is_warned_about() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean("resourceImpl", UnannotatedResourceImpl.class),
              context -> assertThat(context.getBean(ResourceRegistry.class).isEmpty()).isTrue());

      assertThat(warnings)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("resourceImpl")
                  .contains("@ClewResource")
                  .contains("notes")
                  .contains("concrete"));
    }

    @Test
    void a_template_annotation_on_an_interface_method_only_is_warned_about() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean("templateImpl", UnannotatedTemplateImpl.class),
              context -> assertThat(context.getBean(ResourceRegistry.class).isEmpty()).isTrue());

      assertThat(warnings)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("templateImpl")
                  .contains("@ClewResourceTemplate")
                  .contains("note"));
    }

    @Test
    void a_prototype_scoped_prompt_bean_is_skipped_with_a_warning_naming_it() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(
                  "protoReviewer",
                  Reviewer.class,
                  Reviewer::new,
                  definition -> definition.setScope("prototype")),
              context -> assertThat(context.getBean(PromptRegistry.class).all()).isEmpty());

      assertThat(warnings)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("protoReviewer")
                  .contains("@ClewPrompt")
                  .contains("singleton"));
    }

    @Test
    void an_annotated_superclass_method_is_registered() {
      runner
          .withBean(Derived.class)
          .run(context -> {
            assertThat(context.getBean(ToolRegistry.class).find("inherited")).isPresent();
            assertThat(
                    callTool(context, "inherited", "{}")
                        .get("content")
                        .get(0)
                        .get("text")
                        .asString())
                .isEqualTo("from base");
          });
    }

    @Test
    void a_prototype_scoped_tool_bean_is_skipped_with_a_warning_naming_it() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(
                  "protoGreeter",
                  Greeter.class,
                  Greeter::new,
                  definition -> definition.setScope("prototype")),
              context -> assertThat(context.getBean(ToolRegistry.class).find("greet")).isEmpty());

      assertThat(warnings)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("protoGreeter")
                  .contains("prototype")
                  .contains("singleton"));
    }

    @Test
    void a_factory_bean_product_with_tools_is_skipped_with_a_warning_naming_it() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean("greeterFactory", GreeterFactory.class),
              context -> assertThat(context.getBean(ToolRegistry.class).find("greet")).isEmpty());

      assertThat(warnings)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("greeterFactory")
                  .contains("FactoryBean"));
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
    void a_final_tool_method_on_a_proxied_bean_fails_startup() {
      runner
          .withUserConfiguration(CglibProxiedFinalGreeter.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("finalGreeter")
                .contains("hail")
                .contains("final");
          });
    }

    @Test
    void a_final_tool_method_on_a_plain_bean_is_fine() {
      runner
          .withBean(FinalGreeter.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ToolRegistry.class).find("hail")).isPresent();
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

  @Nested
  class Annotation_placeholders {

    private final ApplicationContextRunner paris =
        runner.withPropertyValues("clew.test.city=Paris");

    @Test
    void a_tool_description_resolves_from_the_environment() {
      paris
          .withBean(Placeholders.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode weather = tool(context, "weather");
            assertThat(weather.get("title").asString()).isEqualTo("Weather in Paris");
            assertThat(weather.get("description").asString()).isEqualTo("Looks up Paris");
          });
    }

    @Test
    void a_param_description_resolves() {
      paris
          .withBean(Placeholders.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(
                    tool(context, "weather")
                        .get("inputSchema")
                        .get("properties")
                        .get("city")
                        .get("description")
                        .asString())
                .isEqualTo("A city such as Paris");
            JsonNode argument =
                call(context, "prompts/list", "{}").get("prompts").get(0).get("arguments").get(0);
            assertThat(argument.get("description").asString()).isEqualTo("Days in Paris");
          });
    }

    @Test
    void prompt_and_resource_titles_resolve() {
      paris
          .withBean(Placeholders.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode prompt = call(context, "prompts/list", "{}").get("prompts").get(0);
            assertThat(prompt.get("title").asString()).isEqualTo("Tour of Paris");
            assertThat(prompt.get("description").asString()).isEqualTo("Plans Paris");
            JsonNode resource = call(context, "resources/list", "{}").get("resources").get(0);
            assertThat(resource.get("title").asString()).isEqualTo("Map of Paris");
            assertThat(resource.get("description").asString()).isEqualTo("Draws Paris");
            JsonNode template =
                call(context, "resources/templates/list", "{}").get("resourceTemplates").get(0);
            assertThat(template.get("title").asString()).isEqualTo("Guide to Paris");
            assertThat(template.get("description").asString()).isEqualTo("Describes Paris");
          });
    }

    @Test
    void names_and_uris_are_not_resolved() {
      // The name passes the header-safety validation, so it is advertised exactly as written. The
      // URI fails the absolute-URI validation with its text unresolved, which is the same rule:
      // identity and routing never change with configuration.
      paris
          .withBean(PlaceholderName.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(tool(context, "${x}").get("name").asString()).isEqualTo("${x}");
          });
      paris
          .withBean(PlaceholderUri.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("PlaceholderUri.addressed")
                .contains("has the URI 'file:///${x}', which is not an absolute URI");
          });
    }

    @Test
    void a_header_is_not_resolved() {
      paris
          .withPropertyValues("x=Resolved")
          .withBean(PlaceholderHeader.class)
          .run(context -> {
            // The literal text reaches the header-suffix validation, which rejects '$', '{', '}'.
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("@ClewParam(header = \"${x}\")")
                .doesNotContain("Resolved");
          });
    }

    @Test
    void a_uri_template_is_not_resolved_and_reads_dollar_brace_as_a_variable() {
      // In a URI template, ${x} is the literal $ followed by the variable {x}, so the method
      // lacks a parameter x, whatever the configuration says.
      paris
          .withPropertyValues("x=Resolved")
          .withBean(PlaceholderUriTemplate.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("PlaceholderUriTemplate.file")
                .contains(
                    "has no parameter for the variable 'x' of the URI template"
                        + " 'files://${x}/{name}'")
                .doesNotContain("Resolved");
          });
    }

    @Test
    void an_unresolvable_description_fails_startup_naming_the_handler() {
      paris
          .withBean(Unresolvable.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("Tool method " + Unresolvable.class.getName() + ".lookup")
                .contains("@ClewTool description")
                .contains("has a placeholder that cannot be resolved")
                .contains("clew.test.missing");
          });
    }

    @Test
    void an_escaped_placeholder_is_advertised_literally() {
      paris
          .withBean(Escaped.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(tool(context, "write").get("description").asString())
                .isEqualTo("Writes ${clew.test.city} literally");
          });
    }
  }
}
