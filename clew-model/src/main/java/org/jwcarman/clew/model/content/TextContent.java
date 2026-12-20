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
package org.jwcarman.clew.model.content;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;
import org.jwcarman.clew.model.Annotations;

/**
 * Spec type {@code TextContent} (type {@code text}).
 *
 * <p>Build one with {@link #of(String)}; the optional fields come from the {@code with} methods,
 * which return a copy.
 */
@JsonInclude(Include.NON_NULL)
public record TextContent(
    String text, Annotations annotations, @JsonProperty("_meta") Map<String, Object> meta)
    implements ContentBlock {

  /** Returns a text block with no annotations or metadata. */
  public static TextContent of(String text) {
    return new TextContent(text, null, null);
  }

  /** Returns a copy with the given annotations. */
  public TextContent withAnnotations(Annotations annotations) {
    return new TextContent(text, annotations, meta);
  }

  /** Returns a copy with the given {@code _meta}. */
  public TextContent withMeta(Map<String, Object> meta) {
    return new TextContent(text, annotations, meta);
  }
}
