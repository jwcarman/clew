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
 * Spec type {@code ImageContent} (type {@code image}).
 *
 * <p>Build one with {@link #of(String, String)} from the two required fields; the optional fields
 * come from the {@code with} methods, which return a copy.
 */
@JsonInclude(Include.NON_NULL)
public record ImageContent(
    String data,
    String mimeType,
    Annotations annotations,
    @JsonProperty("_meta") Map<String, Object> meta)
    implements ContentBlock {

  /** Returns an image block of base64 {@code data} with no annotations or metadata. */
  public static ImageContent of(String data, String mimeType) {
    return new ImageContent(data, mimeType, null, null);
  }

  /** Returns a copy with the given annotations. */
  public ImageContent withAnnotations(Annotations annotations) {
    return new ImageContent(data, mimeType, annotations, meta);
  }

  /** Returns a copy with the given {@code _meta}. */
  public ImageContent withMeta(Map<String, Object> meta) {
    return new ImageContent(data, mimeType, annotations, meta);
  }
}
