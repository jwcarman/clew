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
package org.jwcarman.clew.engine.resource;

import java.lang.reflect.Method;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.apps.ViewUris;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.Descriptions;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerNames;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.HeaderSafe;
import org.jwcarman.clew.engine.handler.IconSources;
import org.jwcarman.clew.model.Icon;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.specular.TypeRef;

/**
 * Everything clew knows about one resource method, derived once at startup: its URI, name, title,
 * description and MIME type, and the {@link HandlerMethod} that invokes it.
 *
 * <p>{@code title}, {@code description} and {@code mimeType} are null when the annotation leaves
 * them empty.
 */
public record ResourceSignature(
    String uri,
    String name,
    String title,
    String description,
    String mimeType,
    List<Icon> icons,
    HandlerMethod handler) {

  private static final String LABEL = "Resource method";

  /** Requires the URI, the name and the handler method. */
  public ResourceSignature {
    Objects.requireNonNull(uri, "uri");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(handler, "handler");
    icons = List.copyOf(icons);
  }

  /** Names the resource method in a startup error, as {@link HandlerMethod#describe} does. */
  String subject() {
    return HandlerMethod.describe(LABEL, handler.method(), handler.beanClass());
  }

  /**
   * Derives the signature of {@code method}, annotated with {@link ClewResource}, as a resource of
   * {@code beanClass}.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}, or is
   *     not annotated with {@link ClewResource}
   * @throws IllegalStateException if {@link HandlerMethod#of} rejects the method, if it has a
   *     parameter other than a {@code ClewResourceContext}, if the return type is not one a
   *     resource may return, or if the URI is not absolute or cannot travel in the {@code Mcp-Name}
   *     header
   */
  public static ResourceSignature of(Method method, Class<?> beanClass) {
    return of(method, beanClass, AnnotationText.VERBATIM);
  }

  /**
   * As {@link #of(Method, Class)}, resolving the title and the description with {@code text}; the
   * name and the URI are never resolved.
   *
   * @throws IllegalStateException also if one of them has a placeholder {@code text} cannot resolve
   */
  public static ResourceSignature of(Method method, Class<?> beanClass, AnnotationText text) {
    return of(method, beanClass, text, FileReturnType.NONE);
  }

  /** As {@link #of(Method, Class, AnnotationText)}, for a method that may also return a file. */
  public static ResourceSignature of(
      Method method, Class<?> beanClass, AnnotationText text, FileReturnType<?> files) {
    ClewResource resource = method.getAnnotation(ClewResource.class);
    if (resource == null) {
      throw new IllegalArgumentException(
          "Method %s is not annotated with @ClewResource".formatted(method));
    }
    HandlerMethod handler = HandlerMethod.of(method, beanClass, LABEL, HandlerKind.RESOURCE, text);
    String subject = HandlerMethod.describe(LABEL, method, beanClass);
    requireNoArguments(handler, subject);
    requireResourceResult(handler, subject, files);
    String uri = resource.uri();
    HeaderSafe.requireUri(subject, uri);
    requireAbsolute(subject, uri);
    String mimeType = emptyToNull(resource.mimeType());
    if (ViewUris.isView(uri)) {
      ViewUris.require(subject, uri);
      mimeType = viewMimeType(subject, mimeType);
    }
    return new ResourceSignature(
        uri,
        HandlerNames.nameOrDefault(resource.name(), method),
        emptyToNull(AnnotationText.resolve(text, subject, "@ClewResource title", resource.title())),
        Descriptions.requireHandler(
            "ClewResource",
            method,
            beanClass,
            AnnotationText.resolve(
                text, subject, "@ClewResource description", resource.description())),
        mimeType,
        IconSources.of(subject, method.getAnnotationsByType(ClewIcon.class)),
        handler);
  }

  /** A view is served as {@link AppsExtension#MIME_TYPE}: the default, and the only one allowed. */
  private static String viewMimeType(String subject, String declared) {
    if (declared != null && !declared.equals(AppsExtension.MIME_TYPE)) {
      throw new IllegalStateException(
          ("%s is a view but declares mimeType '%s'; remove it, or use '%s', the only type a view"
                  + " has")
              .formatted(subject, declared, AppsExtension.MIME_TYPE));
    }
    return AppsExtension.MIME_TYPE;
  }

  /**
   * A resource is read by its URI alone, so a {@code ClewResourceContext} is its only parameter.
   */
  private static void requireNoArguments(HandlerMethod handler, String subject) {
    for (HandlerParameter parameter : handler.parameters()) {
      if (!parameter.isContext()) {
        throw new IllegalStateException(
            ("%s has parameter '%s', but a resource takes no arguments; declare no parameter or"
                    + " only a ClewResourceContext")
                .formatted(subject, parameter.name()));
      }
    }
  }

  private static void requireAbsolute(String subject, String uri) {
    String problem;
    try {
      problem = new URI(uri).isAbsolute() ? null : "it has no scheme";
    } catch (URISyntaxException e) {
      problem = e.getMessage();
    }
    if (problem != null) {
      throw new IllegalStateException(
          "%s has the URI '%s', which is not an absolute URI: %s".formatted(subject, uri, problem));
    }
  }

  /**
   * Requires that the handler returns a type a resource may return; shared with resource templates.
   */
  static void requireResourceResult(
      HandlerMethod handler, String subject, FileReturnType<?> files) {
    TypeRef<?> type = handler.resultType();
    if (!isResourceResult(type) && !files.type().isAssignableFrom(type.erasure())) {
      throw new IllegalStateException(
          ("%s returns %s, which a resource cannot return; return String, byte[], a %s, a"
                  + " ResourceContents, a List of ResourceContents or ReadResourceResult")
              .formatted(subject, type.type().getTypeName(), files.type().getName()));
    }
  }

  private static boolean isResourceResult(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    if (List.class.isAssignableFrom(erasure)) {
      return type.typeArgument(List.class, 0).filter(ResourceSignature::isContentsType).isPresent();
    }
    return erasure == String.class
        || erasure == byte[].class
        || ResourceContents.class.isAssignableFrom(erasure)
        || erasure == ReadResourceResult.class;
  }

  /** A {@code ResourceContents} type, or a wildcard bounded above by one. */
  private static boolean isContentsType(TypeRef<?> element) {
    if (element.isWildcard()) {
      return element.upperBounds().stream()
          .anyMatch(bound -> ResourceContents.class.isAssignableFrom(bound.erasure()));
    }
    return ResourceContents.class.isAssignableFrom(element.erasure());
  }

  static String emptyToNull(String value) {
    return value.isEmpty() ? null : value;
  }
}
