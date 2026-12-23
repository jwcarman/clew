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

package org.jwcarman.clew.engine.apps;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import org.jwcarman.clew.api.app.AppVisibility;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.specular.TypeRef;

/**
 * The view a tool links to, and who may call the tool: what {@link ClewApp} says, resolved.
 *
 * @param uri the view's {@code ui://} URI
 * @param visibility who may call the tool; never empty
 */
public record AppLink(String uri, Set<AppVisibility> visibility) {

  private static final Set<AppVisibility> DEFAULT_VISIBILITY =
      Set.of(AppVisibility.MODEL, AppVisibility.APP);

  /** Copies the visibility. */
  public AppLink {
    visibility = Set.copyOf(visibility);
  }

  /**
   * Whether the model never sees the tool: {@link AppVisibility#MODEL} is not among the callers.
   */
  public boolean appOnly() {
    return !visibility.contains(AppVisibility.MODEL);
  }

  /** Whether visibility is the default, both the model and the app; the default is not written. */
  public boolean defaultVisibility() {
    return visibility.equals(DEFAULT_VISIBILITY);
  }

  /**
   * Resolves the link of tool {@code method}: its own {@link ClewApp} wins, else {@code
   * beanClass}'s. A bare value means {@code ui://<toolName>}.
   *
   * @param method the tool method
   * @param beanClass the user class of the bean, where a class-level {@code @ClewApp} is read
   * @param toolName the tool's name
   * @param subject what a startup error is about, as {@code Tool method com.acme.Tools.weather}
   * @return the link, or empty when neither carries {@code @ClewApp}
   * @throws IllegalStateException if the class-level value is empty, a bare tool name is not a
   *     valid view path, the URI is not valid, visibility is empty, or the model may call the tool
   *     and it returns {@code void} (the Apps spec requires linked tools to return content)
   */
  public static Optional<AppLink> of(
      Method method, Class<?> beanClass, String toolName, String subject) {
    ClewApp onClass = beanClass.getAnnotation(ClewApp.class);
    if (onClass != null && onClass.value().isEmpty()) {
      throw new IllegalStateException(
          "%s: a class-level @ClewApp needs a value; give it the view's ui:// URI, as @ClewApp(\"ui://weather\")"
              .formatted(subject));
    }
    ClewApp annotation = method.getAnnotation(ClewApp.class);
    if (annotation == null) {
      annotation = onClass;
    }
    if (annotation == null) {
      return Optional.empty();
    }
    if (annotation.visibility().length == 0) {
      throw new IllegalStateException(
          "%s: @ClewApp visibility is empty; list MODEL, APP or both, or leave it out for both"
              .formatted(subject));
    }
    AppLink link =
        new AppLink(
            uri(annotation, toolName, subject), Set.copyOf(Arrays.asList(annotation.visibility())));
    if (!link.appOnly() && returnsVoid(method, beanClass)) {
      throw new IllegalStateException(
          ("%s returns void, but the model can call it, and a tool linked to a view must still"
                  + " return content for the model; return a value, or set @ClewApp(visibility ="
                  + " AppVisibility.APP) if only the view calls it")
              .formatted(subject));
    }
    return Optional.of(link);
  }

  private static boolean returnsVoid(Method method, Class<?> beanClass) {
    Class<?> erasure = TypeRef.returnType(method, beanClass).erasure();
    return erasure == void.class || erasure == Void.class;
  }

  private static String uri(ClewApp annotation, String toolName, String subject) {
    if (!annotation.value().isEmpty()) {
      ViewUris.require(subject, annotation.value());
      return annotation.value();
    }
    String derived = "ui://" + toolName;
    if (!ViewUris.isValid(derived)) {
      throw new IllegalStateException(
          ("%s: a bare @ClewApp links to ui://<tool name>, but the tool name '%s' is not a valid"
                  + " view path; give @ClewApp a value, as @ClewApp(\"ui://weather\")")
              .formatted(subject, toolName.replaceAll("\\p{Cntrl}", "?")));
    }
    return derived;
  }
}
