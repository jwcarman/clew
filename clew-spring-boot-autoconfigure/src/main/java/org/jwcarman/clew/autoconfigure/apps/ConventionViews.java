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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.engine.apps.AppLink;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.apps.ViewUris;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.StaticResource;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.apps.AppPermission;
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

/**
 * Loads the views that tools link to by convention: each linked {@code ui://} URI that no method
 * view declares is read from {@code classpath:ui/<path>.html}, where {@code <path>} is the URI
 * after {@code ui://}, and registered as a static resource. Nothing is scanned: a file no tool
 * links to is not a view.
 *
 * <p>A file is read once at startup, unless {@code clew.apps.reload} is on, when it is read again
 * on every {@code resources/read}. It must be non-empty, valid UTF-8, and is served as decoded, a
 * byte order mark and line endings included; one that does not start with {@code <!doctype html>}
 * or is larger than {@code clew.apps.size-warning} logs a warning at startup.
 *
 * <p>Each view's metadata is resolved from {@code clew.apps.views.[<path>]}, else {@code
 * clew.apps.defaults}, field by field; a convention view carries it on its descriptor and content,
 * and the returned {@link AppViews} describes it for the method views, which the engine decorates.
 */
public final class ConventionViews {

  private static final Logger LOG = LoggerFactory.getLogger(ConventionViews.class);

  /** The property that sets the size warning, as its messages name it. */
  private static final String SIZE_WARNING = "clew.apps.size-warning";

  /** A loose check of the HTML5 doctype, after an optional byte order mark and whitespace. */
  private static final Pattern DOCTYPE =
      Pattern.compile("\\uFEFF?\\s*<!doctype\\s+html[\\s>]", Pattern.CASE_INSENSITIVE);

  private static final int HASH_DIGITS = 12;
  private static final double MIB = 1024.0 * 1024.0;

  private final ClewProperties.Apps apps;
  private final ClassLoader loader;

  /**
   * Creates the loader of convention views.
   *
   * @param apps the {@code clew.apps} properties
   * @param loader the class loader the files are read with, the application's
   * @throws IllegalStateException if {@code clew.apps.size-warning} is negative
   */
  public ConventionViews(ClewProperties.Apps apps, ClassLoader loader) {
    long sizeWarning = apps.sizeWarning().toBytes();
    if (sizeWarning < 0) {
      throw new IllegalStateException(
          "%s is %d bytes; set it to 0 or more, 0 to turn the warning off"
              .formatted(SIZE_WARNING, sizeWarning));
    }
    this.apps = apps;
    this.loader = loader;
  }

  /**
   * Registers a static resource for every view a tool links to that no method view declares, and
   * describes the views for the handlers. Call it once every tool and resource is registered.
   *
   * @param tools the registered tools, whose links name the views
   * @param resources the registered resources, among them the method views; the convention views
   *     are added to it
   * @return the listing mode, each view's served URI and each view's resolved metadata
   * @throws IllegalStateException if a view's file is missing, empty or not valid UTF-8, or a key
   *     under {@code clew.apps.views} names no view
   */
  public AppViews register(ToolRegistry tools, ResourceRegistry resources) {
    List<String> methodViews =
        resources.resources().stream()
            .map(resource -> resource.signature().uri())
            .filter(ViewUris::isView)
            .toList();
    Map<String, String> conventionViews = new LinkedHashMap<>();
    for (RegisteredTool tool : tools.all()) {
      AppLink link = tool.signature().app();
      if (link != null && !methodViews.contains(link.uri())) {
        conventionViews.putIfAbsent(link.uri(), tool.signature().name());
      }
    }
    List<String> paths = new ArrayList<>();
    conventionViews.keySet().forEach(uri -> paths.add(path(uri, conventionViews.get(uri))));
    methodViews.forEach(uri -> paths.add(ViewUris.path(uri)));
    requireKnownKeys(paths);

    Map<String, String> servedUris = new LinkedHashMap<>();
    Map<String, AppViewMeta> meta = new LinkedHashMap<>();
    conventionViews.forEach((uri, toolName) -> {
      AppViewMeta resolved = meta(ViewUris.path(uri));
      StaticResource view = load(uri, toolName, resolved);
      resources.register(view);
      servedUris.put(uri, view.uri());
      putIfSet(meta, uri, resolved);
    });
    methodViews.forEach(uri -> putIfSet(meta, uri, meta(ViewUris.path(uri))));
    return new AppViews(apps.listing(), servedUris, meta);
  }

  /**
   * The classpath file a convention view is read from, {@code ui/<path>.html}; the native-image
   * hints register exactly this path.
   *
   * @param uri a valid view URI
   * @return the file's path from the classpath root
   */
  public static String file(String uri) {
    return "ui/" + ViewUris.path(uri) + ".html";
  }

  /** The view's path, once its URI is checked: the static registry checks no URI. */
  private static String path(String uri, String toolName) {
    ViewUris.require("View linked by tool '%s'".formatted(toolName), uri);
    return ViewUris.path(uri);
  }

  private void requireKnownKeys(List<String> paths) {
    for (String key : apps.views().keySet()) {
      if (!paths.contains(key)) {
        throw new IllegalStateException(
            "clew.apps.views.[%s] names no view; %s"
                .formatted(
                    key.replaceAll("\\p{Cntrl}", "?"),
                    paths.isEmpty()
                        ? "there are no views"
                        : "the views are: " + String.join(", ", paths)));
      }
    }
  }

  private static void putIfSet(Map<String, AppViewMeta> meta, String uri, AppViewMeta resolved) {
    if (!resolved.isEmpty()) {
      meta.put(uri, resolved);
    }
  }

  /** The view's metadata: each field from the view's own configuration, else the default. */
  private AppViewMeta meta(String path) {
    ClewProperties.View view = apps.views().get(path);
    ClewProperties.Defaults defaults = apps.defaults();
    ClewProperties.Csp own = view == null ? null : view.csp();
    ClewProperties.Csp fallback = defaults.csp();
    List<String> connect = pick(own, fallback, ClewProperties.Csp::connectDomains);
    List<String> resource = pick(own, fallback, ClewProperties.Csp::resourceDomains);
    List<String> frame = pick(own, fallback, ClewProperties.Csp::frameDomains);
    List<String> baseUri = pick(own, fallback, ClewProperties.Csp::baseUriDomains);
    // An empty list is written as nothing, so a policy of only empty lists is none at all.
    AppViewMeta.Csp csp =
        Stream.of(connect, resource, frame, baseUri)
                .allMatch(list -> list == null || list.isEmpty())
            ? null
            : new AppViewMeta.Csp(connect, resource, frame, baseUri);
    Set<AppPermission> permissions =
        view != null && view.permissions() != null ? view.permissions() : defaults.permissions();
    String domain = view != null && view.domain() != null ? view.domain() : defaults.domain();
    Boolean prefersBorder =
        view != null && view.prefersBorder() != null
            ? view.prefersBorder()
            : defaults.prefersBorder();
    return new AppViewMeta(
        csp, permissions == null ? null : Set.copyOf(permissions), domain, prefersBorder);
  }

  private static List<String> pick(
      ClewProperties.Csp own,
      ClewProperties.Csp fallback,
      Function<ClewProperties.Csp, List<String>> field) {
    List<String> value = own == null ? null : field.apply(own);
    if (value == null && fallback != null) {
      value = field.apply(fallback);
    }
    return value == null ? null : List.copyOf(value);
  }

  /** Loads the view's file, checks it, and builds its static resource. */
  private StaticResource load(String uri, String toolName, AppViewMeta meta) {
    String path = file(uri);
    String location = "classpath:" + path;
    String subject = "View '%s'".formatted(uri);
    byte[] bytes =
        read(uri, path, location, "%s (linked by tool '%s')".formatted(subject, toolName));
    String html = decode(bytes, subject, location);
    if (!DOCTYPE.matcher(html).lookingAt()) {
      LOG.warn(
          "{}: {} does not start with <!doctype html>; hosts expect an HTML5 document",
          subject,
          location);
    }
    long sizeWarning = apps.sizeWarning().toBytes();
    if (sizeWarning > 0 && bytes.length > sizeWarning && LOG.isWarnEnabled()) {
      LOG.warn(
          "{}: {} is {} MiB; hosts fetch it whole, so keep views small (see the Apps guide, Size)",
          subject,
          location,
          String.format(Locale.ROOT, "%.1f", bytes.length / MIB));
    }
    boolean reload = apps.reload();
    String servedUri = apps.versionedUris() && !reload ? uri + "?v=" + hash(bytes) : uri;
    long ttlMs = reload ? 0L : apps.ttl().toMillis();
    Map<String, Object> descriptorMeta = meta.isEmpty() ? null : Map.of("ui", meta);
    Resource descriptor =
        new Resource(
            servedUri,
            ViewUris.path(uri),
            title(uri),
            description(uri),
            AppsExtension.MIME_TYPE,
            null,
            null,
            null,
            descriptorMeta);
    Supplier<ReadResourceResult> result;
    if (reload) {
      result =
          () ->
              result(
                  servedUri,
                  decode(read(uri, path, location, subject), subject, location),
                  meta,
                  ttlMs);
    } else {
      ReadResourceResult fixed = result(servedUri, html, meta, ttlMs);
      result = () -> fixed;
    }
    return new StaticResource(descriptor, result, reload);
  }

  private String title(String uri) {
    ClewProperties.View view = apps.views().get(ViewUris.path(uri));
    return view == null ? null : view.title();
  }

  private String description(String uri) {
    ClewProperties.View view = apps.views().get(ViewUris.path(uri));
    return view == null ? null : view.description();
  }

  private static ReadResourceResult result(
      String servedUri, String html, AppViewMeta meta, long ttlMs) {
    TextResourceContents contents =
        TextResourceContents.of(servedUri, html).withMimeType(AppsExtension.MIME_TYPE);
    return ReadResourceResult.of(meta.isEmpty() ? contents : contents.withUi(meta))
        .withCacheScope(CacheScope.PUBLIC)
        .withTtlMs(ttlMs);
  }

  /**
   * The bytes of the view's file.
   *
   * @param missingSubject what a missing file's error is about
   */
  private byte[] read(String uri, String path, String location, String missingSubject) {
    ClassPathResource file = new ClassPathResource(path, loader);
    if (!file.exists()) {
      throw new IllegalStateException(
          "%s: %s was not found; add the file, or declare a @ClewResource with uri \"%s\""
              .formatted(missingSubject, location, uri));
    }
    try {
      return file.getContentAsByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(location + " could not be read", e);
    }
  }

  /** The file's text, decoded strictly so that invalid UTF-8 fails rather than being replaced. */
  private static String decode(byte[] bytes, String subject, String location) {
    if (bytes.length == 0) {
      throw new IllegalStateException("%s: %s is empty".formatted(subject, location));
    }
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException e) {
      throw new IllegalStateException(
          "%s: %s is not valid UTF-8; save it as UTF-8".formatted(subject, location), e);
    }
  }

  /** The first {@value #HASH_DIGITS} lowercase hex digits of the SHA-256 of {@code bytes}. */
  private static String hash(byte[] bytes) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
          .substring(0, HASH_DIGITS);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
