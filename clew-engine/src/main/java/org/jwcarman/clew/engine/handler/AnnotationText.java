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
package org.jwcarman.clew.engine.handler;

/**
 * Resolves the text of a handler annotation's {@code title} or {@code description}, once, at
 * startup. The scanner supplies one that resolves configuration placeholders; {@link #VERBATIM}
 * returns the text unchanged.
 *
 * <p>Only titles and descriptions are resolved. Names, URIs, URI templates, input schemas and
 * headers are a handler's identity and routing, and never pass through here.
 */
@FunctionalInterface
public interface AnnotationText {

  /** Returns the text unchanged. */
  AnnotationText VERBATIM = text -> text;

  /**
   * Returns {@code text} with its placeholders resolved.
   *
   * @throws IllegalArgumentException if a placeholder cannot be resolved
   */
  String resolve(String text);

  /**
   * Resolves one annotation attribute: empty text stays empty, and a placeholder that cannot be
   * resolved becomes a startup error naming the handler and the attribute.
   *
   * @param subject names the handler method, as {@link HandlerMethod#describe} does
   * @param attribute names the attribute, such as {@code "@ClewTool description"}
   * @throws IllegalStateException if {@link #resolve} rejects the text
   */
  default String resolve(String subject, String attribute, String text) {
    if (text.isEmpty()) {
      return text;
    }
    try {
      return resolve(text);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(
          "%s: its %s has a placeholder that cannot be resolved: %s"
              .formatted(subject, attribute, e.getMessage()),
          e);
    }
  }
}
