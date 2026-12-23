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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.apps.ViewUris;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.Descriptions;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerNames;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.HeaderSafe;
import org.jwcarman.clew.engine.handler.IconSources;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.handler.StringSourced;
import org.jwcarman.clew.model.Icon;

/**
 * Everything clew knows about one resource template method, derived once at startup: its URI
 * template (as written and parsed), name, title, description and MIME type, and the {@link
 * HandlerMethod} that invokes it.
 *
 * <p>{@code title}, {@code description} and {@code mimeType} are null when the annotation leaves
 * them empty.
 */
public final class ResourceTemplateSignature {

  /** Starts every startup error about a resource template method. */
  static final String LABEL = "Resource template method";

  private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:.*");

  private final String name;
  private final String title;
  private final String description;
  private final String mimeType;
  private final List<Icon> icons;
  private final HandlerMethod handler;
  private final UriTemplate template;

  private ResourceTemplateSignature(
      String name,
      String title,
      String description,
      String mimeType,
      List<Icon> icons,
      HandlerMethod handler,
      UriTemplate template) {
    this.name = Objects.requireNonNull(name, "name");
    this.title = title;
    this.description = description;
    this.mimeType = mimeType;
    this.icons = List.copyOf(icons);
    this.handler = Objects.requireNonNull(handler, "handler");
    this.template = Objects.requireNonNull(template, "template");
  }

  /** Returns the template method's name. */
  public String name() {
    return name;
  }

  /** Returns the title, or null when the annotation leaves it empty. */
  public String title() {
    return title;
  }

  /** Returns the description, or null when the annotation leaves it empty. */
  public String description() {
    return description;
  }

  /** Returns the MIME type, or null when the annotation leaves it empty. */
  public String mimeType() {
    return mimeType;
  }

  /** Returns the template's icons. */
  public List<Icon> icons() {
    return icons;
  }

  /** Returns the handler method that invokes the template. */
  public HandlerMethod handler() {
    return handler;
  }

  /** Returns the URI template as written. */
  public String uriTemplate() {
    return template.template();
  }

  /** Returns the template's variable names, in the order the template names them. */
  public List<String> variables() {
    return template.variables();
  }

  /** Returns the template with its variable names removed; equal skeletons match the same URIs. */
  String skeleton() {
    return template.skeleton();
  }

  /** Returns the parsed template, for matching a requested URI. */
  UriTemplate parsed() {
    return template;
  }

  /**
   * Derives the signature of {@code method}, annotated with {@link ClewResourceTemplate}, as a
   * resource template of {@code beanClass}, whose variables {@code converter} converts.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}, or is
   *     not annotated with {@link ClewResourceTemplate}
   * @throws IllegalStateException if {@link HandlerMethod#of} rejects the method; if the template
   *     does not parse, has no variable, has no scheme or cannot travel in the {@code Mcp-Name}
   *     header; if the parameters other than a {@code ClewResourceContext} are not exactly the
   *     template's variables; if {@code converter} cannot convert a parameter's type; or if the
   *     return type is not one a resource may return
   */
  public static ResourceTemplateSignature of(
      Method method, Class<?> beanClass, StringConverter converter) {
    return of(method, beanClass, converter, AnnotationText.VERBATIM);
  }

  /**
   * As {@link #of(Method, Class, StringConverter)}, resolving the title, the description and each
   * parameter description with {@code text}; the name and the URI template are never resolved.
   *
   * @throws IllegalStateException also if one of them has a placeholder {@code text} cannot resolve
   */
  public static ResourceTemplateSignature of(
      Method method, Class<?> beanClass, StringConverter converter, AnnotationText text) {
    return of(method, beanClass, converter, text, FileReturnType.NONE);
  }

  /**
   * As {@link #of(Method, Class, StringConverter, AnnotationText)}, for a method that may also
   * return a file.
   */
  public static ResourceTemplateSignature of(
      Method method,
      Class<?> beanClass,
      StringConverter converter,
      AnnotationText text,
      FileReturnType<?> files) {
    ClewResourceTemplate annotation = method.getAnnotation(ClewResourceTemplate.class);
    if (annotation == null) {
      throw new IllegalArgumentException(
          "Method %s is not annotated with @ClewResourceTemplate".formatted(method));
    }
    HandlerMethod handler = HandlerMethod.of(method, beanClass, LABEL, HandlerKind.RESOURCE, text);
    String subject = HandlerMethod.describe(LABEL, method, beanClass);
    String uriTemplate = annotation.uriTemplate();
    HeaderSafe.requireUri(subject, uriTemplate);
    if (ViewUris.isView(uriTemplate)) {
      throw new IllegalStateException(
          ("%s has the URI template '%s': a view cannot be a resource template; declare a"
                  + " @ClewResource per view")
              .formatted(subject, uriTemplate));
    }
    UriTemplate template = parse(subject, uriTemplate);
    requireVariablesAsParameters(subject, template, handler);
    StringSourced.requireConvertible(handler, LABEL, converter);
    ResourceSignature.requireResourceResult(handler, subject, files);
    String description =
        Descriptions.requireHandler(
            "ClewResourceTemplate",
            method,
            beanClass,
            AnnotationText.resolve(
                text, subject, "@ClewResourceTemplate description", annotation.description()));
    Descriptions.requireParameters(handler);
    return new ResourceTemplateSignature(
        HandlerNames.nameOrDefault(annotation.name(), method),
        ResourceSignature.emptyToNull(
            AnnotationText.resolve(
                text, subject, "@ClewResourceTemplate title", annotation.title())),
        description,
        ResourceSignature.emptyToNull(annotation.mimeType()),
        IconSources.of(subject, method.getAnnotationsByType(ClewIcon.class)),
        handler,
        template);
  }

  private static UriTemplate parse(String subject, String text) {
    UriTemplate template;
    try {
      template = UriTemplate.parse(text);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("%s: %s".formatted(subject, e.getMessage()), e);
    }
    if (template.variables().isEmpty()) {
      throw new IllegalStateException(
          "%s has the URI template '%s', which has no variable; use @ClewResource for a fixed URI"
              .formatted(subject, text));
    }
    if (!SCHEME.matcher(text).matches()) {
      throw new IllegalStateException(
          "%s has the URI template '%s', which does not start with a scheme such as 'docs:'"
              .formatted(subject, text));
    }
    return template;
  }

  /**
   * The variables bind the parameters by name, so the parameters other than a {@code
   * ClewResourceContext} must be exactly the variables: every variable bound, and no parameter left
   * without a value.
   */
  private static void requireVariablesAsParameters(
      String subject, UriTemplate template, HandlerMethod handler) {
    List<String> unbound = new ArrayList<>(template.variables());
    for (HandlerParameter parameter : handler.parameters()) {
      if (parameter.isContext()) {
        continue;
      }
      if (!unbound.remove(parameter.name())) {
        throw new IllegalStateException(
            ("%s has parameter '%s', which is not a variable of the URI template '%s'; name each"
                    + " parameter after a variable, or rename it with @ClewParam(name = ...)")
                .formatted(subject, parameter.name(), template.template()));
      }
    }
    if (!unbound.isEmpty()) {
      throw new IllegalStateException(
          "%s has no parameter for the variable '%s' of the URI template '%s'"
              .formatted(subject, unbound.getFirst(), template.template()));
    }
  }
}
