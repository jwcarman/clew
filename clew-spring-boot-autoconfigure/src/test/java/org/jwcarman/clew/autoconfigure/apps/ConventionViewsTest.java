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

package org.jwcarman.clew.autoconfigure.apps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.engine.apps.AppListing;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.resource.RegisteredResource;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.ResourceSignature;
import org.jwcarman.clew.engine.resource.StaticResource;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.apps.AppPermission;
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ConventionViewsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String DOCTYPE = "<!doctype html>\n";
  private static final String WEATHER = "ui://weather";
  private static final String WEATHER_FILE = "ui/weather.html";
  private static final int MIB = 1024 * 1024;

  @TempDir Path root;

  /** Links {@code ui://weather}, by a bare {@code @ClewApp}. */
  public static class WeatherTool {
    @ClewTool(description = "Weather")
    @ClewApp
    public String weather() {
      return "";
    }
  }

  /** Links {@code ui://labyrinth/map}. */
  public static class MapTool {
    @ClewTool(name = "show_map", description = "Map")
    @ClewApp("ui://labyrinth/map")
    public String showMap() {
      return "";
    }
  }

  /** A second tool linking {@code ui://weather}. */
  public static class ForecastTool {
    @ClewTool(description = "Forecast")
    @ClewApp(WEATHER)
    public String forecast() {
      return "";
    }
  }

  /** A tool that links no view. */
  public static class PlainTool {
    @ClewTool(description = "Plain")
    public String plain() {
      return "";
    }
  }

  /** The method view {@code ui://weather}. */
  public static class WeatherView {
    @ClewResource(uri = WEATHER, name = "weather-view", description = "Weather view")
    public String view() {
      return DOCTYPE;
    }
  }

  private static ToolRegistry tools(Object... beans) {
    ToolRegistry tools = new ToolRegistry();
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(JSON);
    for (Object bean : beans) {
      for (Method method : bean.getClass().getMethods()) {
        if (method.isAnnotationPresent(ClewTool.class)) {
          tools.register(
              RegisteredTool.of(
                  ToolSignature.of(method, bean.getClass()), schemas, bean, JSON, false));
        }
      }
    }
    return tools;
  }

  private static ResourceRegistry resources(Object... beans) {
    ResourceRegistry resources = new ResourceRegistry();
    for (Object bean : beans) {
      for (Method method : bean.getClass().getMethods()) {
        if (method.isAnnotationPresent(ClewResource.class)) {
          resources.register(
              RegisteredResource.of(ResourceSignature.of(method, bean.getClass()), bean));
        }
      }
    }
    return resources;
  }

  /** Binds {@code clew.apps} from {@code properties}, each {@code name=value}, as Spring does. */
  private static ClewProperties.Apps apps(String... properties) {
    Map<String, String> source = new LinkedHashMap<>();
    for (String property : properties) {
      int equals = property.indexOf('=');
      source.put(property.substring(0, equals), property.substring(equals + 1));
    }
    return new Binder(new MapConfigurationPropertySource(source))
        .bindOrCreate("clew.apps", ClewProperties.Apps.class);
  }

  private ClassLoader loader() {
    return loader(root);
  }

  private static ClassLoader loader(Path classpathRoot) {
    try {
      return new URLClassLoader(new URL[] {classpathRoot.toUri().toURL()}, null);
    } catch (MalformedURLException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void write(String path, String content) {
    write(path, content.getBytes(StandardCharsets.UTF_8));
  }

  private void write(String path, byte[] content) {
    write(root, path, content);
  }

  private static void write(Path classpathRoot, String path, byte[] content) {
    try {
      Path file = classpathRoot.resolve(path);
      Files.createDirectories(file.getParent());
      Files.write(file, content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A view of exactly {@code size} bytes: the doctype, then padding. */
  private static byte[] ofSize(int size) {
    byte[] content = new byte[size];
    Arrays.fill(content, (byte) 'a');
    byte[] doctype = DOCTYPE.getBytes(StandardCharsets.UTF_8);
    System.arraycopy(doctype, 0, content, 0, doctype.length);
    return content;
  }

  private static StaticResource only(ResourceRegistry resources) {
    assertThat(resources.statics()).hasSize(1);
    return resources.statics().getFirst();
  }

  private static TextResourceContents text(ReadResourceResult result) {
    assertThat(result.contents()).hasSize(1);
    return (TextResourceContents) result.contents().getFirst();
  }

  private static List<ILoggingEvent> warnings(Runnable task) {
    return LogCapture.capture(ConventionViews.class, Level.WARN, task);
  }

  private static String sha12(byte[] content) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(content))
          .substring(0, 12);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Nested
  class Loading {

    @Test
    void a_nested_path_loads_the_file_at_that_path() {
      write("ui/labyrinth/map.html", DOCTYPE + "map");
      ResourceRegistry resources = resources();

      AppViews views =
          new ConventionViews(apps(), loader()).register(tools(new MapTool()), resources);

      StaticResource view = only(resources);
      assertThat(view.uri()).isEqualTo("ui://labyrinth/map");
      assertThat(view.descriptor().name()).isEqualTo("labyrinth/map");
      assertThat(view.descriptor().mimeType()).isEqualTo(AppsExtension.MIME_TYPE);
      assertThat(view.reloads()).isFalse();
      TextResourceContents contents = text(view.read().get());
      assertThat(contents.uri()).isEqualTo("ui://labyrinth/map");
      assertThat(contents.mimeType()).isEqualTo(AppsExtension.MIME_TYPE);
      assertThat(contents.text()).isEqualTo(DOCTYPE + "map");
      assertThat(views.servedUri("ui://labyrinth/map")).isEqualTo("ui://labyrinth/map");
      assertThat(views.listing()).isEqualTo(AppListing.ALL);
    }

    @Test
    void a_method_view_is_not_loaded_from_a_file() {
      ResourceRegistry resources = resources(new WeatherView());

      new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources);

      assertThat(resources.statics()).isEmpty();
    }

    @Test
    void a_view_linked_by_two_tools_is_loaded_once() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      new ConventionViews(apps(), loader())
          .register(tools(new WeatherTool(), new ForecastTool()), resources);

      assertThat(only(resources).uri()).isEqualTo(WEATHER);
    }

    @Test
    void no_linked_tool_means_no_view_and_no_description() {
      ResourceRegistry resources = resources();

      AppViews views =
          new ConventionViews(apps(), loader()).register(tools(new PlainTool()), resources);

      assertThat(resources.statics()).isEmpty();
      assertThat(views.meta(WEATHER)).isEmpty();
      assertThat(views.servedUri(WEATHER)).isEqualTo(WEATHER);
    }

    @Test
    void the_title_and_description_come_from_configuration() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      new ConventionViews(
              apps(
                  "clew.apps.views.[weather].title=The weather",
                  "clew.apps.views.[weather].description=Today's weather"),
              loader())
          .register(tools(new WeatherTool()), resources);

      Resource descriptor = only(resources).descriptor();
      assertThat(descriptor.title()).isEqualTo("The weather");
      assertThat(descriptor.description()).isEqualTo("Today's weather");
    }

    @Test
    void a_convention_views_configured_metadata_is_not_in_app_views_meta() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      AppViews views =
          new ConventionViews(apps("clew.apps.views.[weather].prefers-border=true"), loader())
              .register(tools(new WeatherTool()), resources);

      assertThat(only(resources).uri()).isEqualTo(WEATHER);
      assertThat(views.meta(WEATHER)).isEmpty();
    }

    @Test
    void title_and_description_are_absent_unless_configured() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources);

      Resource descriptor = only(resources).descriptor();
      assertThat(descriptor.title()).isNull();
      assertThat(descriptor.description()).isNull();
    }
  }

  @Nested
  class Startup_checks {

    @Test
    void a_missing_file_fails_naming_the_path_and_the_tool() {
      ConventionViews views = new ConventionViews(apps(), loader());
      ToolRegistry tools = tools(new WeatherTool());
      ResourceRegistry resources = resources();

      assertThatThrownBy(() -> views.register(tools, resources))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "View 'ui://weather' (linked by tool 'weather'): classpath:ui/weather.html was not"
                  + " found; add the file, or declare a @ClewResource with uri \"ui://weather\"");
    }

    @Test
    void an_empty_file_fails() {
      write(WEATHER_FILE, "");
      ConventionViews views = new ConventionViews(apps(), loader());
      ToolRegistry tools = tools(new WeatherTool());
      ResourceRegistry resources = resources();

      assertThatThrownBy(() -> views.register(tools, resources))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("View 'ui://weather': classpath:ui/weather.html is empty");
    }

    @Test
    void a_file_without_a_doctype_warns() {
      write(WEATHER_FILE, "<html></html>");
      ResourceRegistry resources = resources();

      List<ILoggingEvent> warnings =
          warnings(() ->
              new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources));

      assertThat(warnings)
          .extracting(ILoggingEvent::getFormattedMessage)
          .containsExactly(
              "View 'ui://weather': classpath:ui/weather.html does not start with <!doctype"
                  + " html>; hosts expect an HTML5 document");
      assertThat(only(resources).uri()).isEqualTo(WEATHER);
    }

    @Test
    void the_doctype_is_found_in_any_case_after_leading_whitespace() {
      write(WEATHER_FILE, " \n\t<!DOCTYPE HTML>\n<html></html>");

      List<ILoggingEvent> warnings =
          warnings(() ->
              new ConventionViews(apps(), loader())
                  .register(tools(new WeatherTool()), resources()));

      assertThat(warnings).isEmpty();
    }

    @Test
    void a_key_naming_no_view_fails_listing_the_views() {
      write(WEATHER_FILE, DOCTYPE);
      write("ui/labyrinth/map.html", DOCTYPE);
      ConventionViews views =
          new ConventionViews(apps("clew.apps.views.[wether].prefers-border=true"), loader());
      ToolRegistry tools = tools(new WeatherTool(), new MapTool());
      ResourceRegistry resources = resources();

      assertThatThrownBy(() -> views.register(tools, resources))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "clew.apps.views.[wether] names no view; the views are: weather, labyrinth/map");
    }

    @Test
    void a_key_naming_a_method_view_is_a_view() {
      ResourceRegistry resources = resources(new WeatherView());

      AppViews views =
          new ConventionViews(apps("clew.apps.views.[weather].prefers-border=true"), loader())
              .register(tools(new WeatherTool()), resources);

      assertThat(views.meta(WEATHER)).contains(new AppViewMeta(null, null, null, true));
    }

    @Test
    void a_key_with_no_views_at_all_fails() {
      ConventionViews views =
          new ConventionViews(apps("clew.apps.views.[weather].domain=x"), loader());
      ToolRegistry tools = tools(new PlainTool());
      ResourceRegistry resources = resources();

      assertThatThrownBy(() -> views.register(tools, resources))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("clew.apps.views.[weather] names no view; there are no views");
    }

    @Test
    void an_unknown_permission_fails_binding() {
      assertThatThrownBy(() -> apps("clew.apps.defaults.permissions=telepathy"))
          .isInstanceOf(BindException.class)
          .hasMessageContaining("clew.apps.defaults.permissions");
    }
  }

  @Nested
  class Encoding {

    @Test
    void a_bom_and_crlf_file_is_served_unchanged() {
      byte[] content =
          ("\uFEFF<!doctype html>\r\n<html>\r\n<p>café</p>\r\n</html>\r\n")
              .getBytes(StandardCharsets.UTF_8);
      write(WEATHER_FILE, content);
      ResourceRegistry resources = resources();

      List<ILoggingEvent> warnings =
          warnings(() ->
              new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources));

      assertThat(warnings).isEmpty();
      String served = text(only(resources).read().get()).text();
      assertThat(served).isEqualTo(new String(content, StandardCharsets.UTF_8));
      assertThat(served.getBytes(StandardCharsets.UTF_8)).isEqualTo(content);
    }

    @Test
    void a_latin1_file_fails_naming_the_path() {
      write(WEATHER_FILE, "<!doctype html>\n<p>café</p>\n".getBytes(StandardCharsets.ISO_8859_1));
      ConventionViews views = new ConventionViews(apps(), loader());
      ToolRegistry tools = tools(new WeatherTool());
      ResourceRegistry resources = resources();

      assertThatThrownBy(() -> views.register(tools, resources))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "View 'ui://weather': classpath:ui/weather.html is not valid UTF-8; save it as"
                  + " UTF-8");
    }
  }

  @Nested
  class Size {

    private List<String> sizeWarnings(ClewProperties.Apps apps, int size) {
      write(WEATHER_FILE, ofSize(size));
      return warnings(() ->
              new ConventionViews(apps, loader()).register(tools(new WeatherTool()), resources()))
          .stream()
          .map(ILoggingEvent::getFormattedMessage)
          .toList();
    }

    @Test
    void a_file_over_one_mebibyte_warns_by_default() {
      assertThat(sizeWarnings(apps(), MIB + 1))
          .containsExactly(
              "View 'ui://weather': classpath:ui/weather.html is 1.0 MiB; hosts fetch it whole,"
                  + " so keep views small (see the Apps guide, Size)");
    }

    @Test
    void a_file_of_exactly_one_mebibyte_does_not_warn() {
      assertThat(sizeWarnings(apps(), MIB)).isEmpty();
    }

    @Test
    void the_size_is_written_in_mebibytes_with_one_decimal() {
      assertThat(sizeWarnings(apps(), MIB + MIB * 4 / 10))
          .singleElement()
          .asString()
          .contains("is 1.4 MiB;");
    }

    @Test
    void the_threshold_follows_the_size_warning_property() {
      ClewProperties.Apps apps = apps("clew.apps.size-warning=10KB");

      assertThat(sizeWarnings(apps, 10 * 1024 + 1)).hasSize(1);
      assertThat(sizeWarnings(apps, 10 * 1024)).isEmpty();
    }

    @Test
    void zero_turns_the_warning_off() {
      assertThat(sizeWarnings(apps("clew.apps.size-warning=0"), 2 * MIB)).isEmpty();
    }

    @Test
    void a_negative_size_fails() {
      ClewProperties.Apps apps = apps("clew.apps.size-warning=-1B");
      ClassLoader loader = loader();

      assertThatThrownBy(() -> new ConventionViews(apps, loader))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "clew.apps.size-warning is -1 bytes; set it to 0 or more, 0 to turn the warning"
                  + " off");
    }

    @Test
    void a_reloading_view_warns_once_at_startup_and_not_on_reads() {
      write(WEATHER_FILE, ofSize(MIB + 1));
      ResourceRegistry resources = resources();

      List<ILoggingEvent> startup =
          warnings(() ->
              new ConventionViews(apps("clew.apps.reload=true"), loader())
                  .register(tools(new WeatherTool()), resources));
      List<ILoggingEvent> reads = warnings(() -> only(resources).read().get());

      assertThat(startup).hasSize(1);
      assertThat(reads).isEmpty();
    }
  }

  @Nested
  class Caching {

    @Test
    void a_view_is_public_for_an_hour_by_default() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources);

      ReadResourceResult result = only(resources).read().get();
      assertThat(result.cacheScope()).isEqualTo(CacheScope.PUBLIC);
      assertThat(result.ttlMs()).isEqualTo(3_600_000L);
    }

    @Test
    void the_ttl_follows_configuration() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      new ConventionViews(apps("clew.apps.ttl=5m"), loader())
          .register(tools(new WeatherTool()), resources);

      assertThat(only(resources).read().get().ttlMs()).isEqualTo(300_000L);
    }
  }

  @Nested
  class Versioning {

    @Test
    void a_versioned_view_is_served_under_its_content_hash() {
      byte[] content = (DOCTYPE + "v1").getBytes(StandardCharsets.UTF_8);
      write(WEATHER_FILE, content);
      ResourceRegistry resources = resources();

      AppViews views =
          new ConventionViews(apps("clew.apps.versioned-uris=true"), loader())
              .register(tools(new WeatherTool()), resources);

      String served = WEATHER + "?v=" + sha12(content);
      assertThat(served).matches("ui://weather\\?v=[0-9a-f]{12}");
      StaticResource view = only(resources);
      assertThat(view.uri()).isEqualTo(served);
      assertThat(view.descriptor().name()).isEqualTo("weather");
      assertThat(text(view.read().get()).uri()).isEqualTo(served);
      assertThat(views.servedUri(WEATHER)).isEqualTo(served);
    }

    @Test
    void the_hash_changes_when_the_content_changes(@TempDir Path other) {
      write(WEATHER_FILE, DOCTYPE + "v1");
      write(other, WEATHER_FILE, (DOCTYPE + "v2").getBytes(StandardCharsets.UTF_8));
      ClewProperties.Apps apps = apps("clew.apps.versioned-uris=true");

      String first =
          new ConventionViews(apps, loader())
              .register(tools(new WeatherTool()), resources())
              .servedUri(WEATHER);
      String second =
          new ConventionViews(apps, loader(other))
              .register(tools(new WeatherTool()), resources())
              .servedUri(WEATHER);

      assertThat(first).startsWith(WEATHER + "?v=");
      assertThat(second).startsWith(WEATHER + "?v=").isNotEqualTo(first);
    }

    @Test
    void views_are_plain_when_versioning_is_off() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources);

      assertThat(only(resources).uri()).isEqualTo(WEATHER);
    }
  }

  @Nested
  class Reload {

    @Test
    void a_reloading_view_is_read_again_on_every_request() {
      write(WEATHER_FILE, DOCTYPE + "before");
      ResourceRegistry resources = resources();

      new ConventionViews(apps("clew.apps.reload=true"), loader())
          .register(tools(new WeatherTool()), resources);
      StaticResource view = only(resources);
      String before = text(view.read().get()).text();
      write(WEATHER_FILE, DOCTYPE + "after");
      String after = text(view.read().get()).text();

      assertThat(view.reloads()).isTrue();
      assertThat(before).isEqualTo(DOCTYPE + "before");
      assertThat(after).isEqualTo(DOCTYPE + "after");
    }

    @Test
    void without_reload_a_view_keeps_the_content_read_at_startup() {
      write(WEATHER_FILE, DOCTYPE + "before");
      ResourceRegistry resources = resources();

      new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources);
      StaticResource view = only(resources);
      write(WEATHER_FILE, DOCTYPE + "after");

      assertThat(view.reloads()).isFalse();
      assertThat(text(view.read().get()).text()).isEqualTo(DOCTYPE + "before");
    }

    @Test
    void reloading_uses_a_zero_ttl_and_plain_uris() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();

      AppViews views =
          new ConventionViews(
                  apps(
                      "clew.apps.reload=true", "clew.apps.versioned-uris=true", "clew.apps.ttl=5m"),
                  loader())
              .register(tools(new WeatherTool()), resources);

      StaticResource view = only(resources);
      assertThat(view.uri()).isEqualTo(WEATHER);
      assertThat(views.servedUri(WEATHER)).isEqualTo(WEATHER);
      ReadResourceResult result = view.read().get();
      assertThat(result.ttlMs()).isZero();
      assertThat(result.cacheScope()).isEqualTo(CacheScope.PUBLIC);
    }

    @Test
    void a_file_emptied_while_reloading_fails_the_read() {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();
      new ConventionViews(apps("clew.apps.reload=true"), loader())
          .register(tools(new WeatherTool()), resources);
      StaticResource view = only(resources);
      write(WEATHER_FILE, "");
      Supplier<ReadResourceResult> read = view.read();

      assertThatThrownBy(read::get)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("View 'ui://weather': classpath:ui/weather.html is empty");
    }
  }

  @Nested
  class Metadata {

    private StaticResource view(String... properties) {
      write(WEATHER_FILE, DOCTYPE);
      ResourceRegistry resources = resources();
      new ConventionViews(apps(properties), loader()).register(tools(new WeatherTool()), resources);
      return only(resources);
    }

    private static AppViewMeta ui(Map<String, Object> meta) {
      assertThat(meta).containsOnlyKeys("ui");
      return (AppViewMeta) meta.get("ui");
    }

    @Test
    void no_metadata_writes_no_meta() {
      StaticResource view = view();

      assertThat(view.descriptor().meta()).isNull();
      assertThat(text(view.read().get()).meta()).isNull();
    }

    @Test
    void the_defaults_apply_to_every_view() {
      AppViewMeta expected =
          new AppViewMeta(
              new AppViewMeta.Csp(List.of("https://api.example"), null, null, null),
              Set.of(AppPermission.CAMERA),
              "weather.example",
              true);

      StaticResource view =
          view(
              "clew.apps.defaults.csp.connect-domains=https://api.example",
              "clew.apps.defaults.permissions=camera",
              "clew.apps.defaults.domain=weather.example",
              "clew.apps.defaults.prefers-border=true");

      assertThat(ui(view.descriptor().meta())).isEqualTo(expected);
      assertThat(ui(text(view.read().get()).meta())).isEqualTo(expected);
    }

    @Test
    void a_per_view_value_replaces_the_default_field_by_field_without_merging_lists() {
      StaticResource view =
          view(
              "clew.apps.defaults.csp.connect-domains=https://a.example,https://b.example",
              "clew.apps.defaults.csp.resource-domains=https://cdn.example",
              "clew.apps.defaults.permissions=camera",
              "clew.apps.defaults.domain=default.example",
              "clew.apps.defaults.prefers-border=true",
              "clew.apps.views.[weather].csp.connect-domains=https://c.example",
              "clew.apps.views.[weather].permissions=clipboard-write",
              "clew.apps.views.[weather].prefers-border=false");

      assertThat(ui(view.descriptor().meta()))
          .isEqualTo(
              new AppViewMeta(
                  new AppViewMeta.Csp(
                      List.of("https://c.example"), List.of("https://cdn.example"), null, null),
                  Set.of(AppPermission.CLIPBOARD_WRITE),
                  "default.example",
                  false));
    }

    @Test
    void an_empty_per_view_list_clears_the_default_and_writes_no_policy() {
      StaticResource view =
          view(
              "clew.apps.defaults.csp.connect-domains=https://a.example",
              "clew.apps.views.[weather].csp.connect-domains=");

      assertThat(view.descriptor().meta()).isNull();
    }

    @Test
    void a_permission_binds_by_its_wire_name_too() {
      StaticResource view = view("clew.apps.views.[weather].permissions=clipboardWrite,microphone");

      assertThat(ui(view.descriptor().meta()).permissions())
          .containsExactlyInAnyOrder(AppPermission.CLIPBOARD_WRITE, AppPermission.MICROPHONE);
    }

    @Test
    void the_resolved_metadata_is_described_for_method_views() {
      ResourceRegistry resources = resources(new WeatherView());

      AppViews views =
          new ConventionViews(apps("clew.apps.defaults.domain=weather.example"), loader())
              .register(tools(new WeatherTool()), resources);

      assertThat(views.meta(WEATHER))
          .contains(new AppViewMeta(null, null, "weather.example", null));
    }

    @Test
    void a_method_view_without_metadata_is_described_with_none() {
      ResourceRegistry resources = resources(new WeatherView());

      AppViews views =
          new ConventionViews(apps(), loader()).register(tools(new WeatherTool()), resources);

      assertThat(views.meta(WEATHER)).isEmpty();
    }

    @Test
    void a_placeholder_in_a_value_resolves() {
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class))
          .withBean(WeatherTool.class)
          .withPropertyValues(
              "api.host=https://api.example",
              "clew.apps.views.[weather].csp.connect-domains=${api.host}")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(
                    context
                        .getBean(ClewProperties.class)
                        .apps()
                        .views()
                        .get("weather")
                        .csp()
                        .connectDomains())
                .containsExactly("https://api.example");
            StaticResource view = only(context.getBean(ResourceRegistry.class));
            assertThat(ui(view.descriptor().meta()).csp().connectDomains())
                .containsExactly("https://api.example");
          });
    }
  }
}
