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
import org.jwcarman.clew.model.resource.ResourceContents;

/**
 * Spec type {@code EmbeddedResource} (type {@code resource}).
 *
 * <p>Build one with {@link #of(ResourceContents)}; the optional fields come from the {@code with}
 * methods, which return a copy.
 */
@JsonInclude(Include.NON_NULL)
public record EmbeddedResource(
    ResourceContents resource,
    Annotations annotations,
    @JsonProperty("_meta") Map<String, Object> meta)
    implements ContentBlock {

  /** Returns a block embedding {@code resource}, with no annotations or metadata. */
  public static EmbeddedResource of(ResourceContents resource) {
    return new EmbeddedResource(resource, null, null);
  }

  /** Returns a copy with the given annotations. */
  public EmbeddedResource withAnnotations(Annotations annotations) {
    return new EmbeddedResource(resource, annotations, meta);
  }

  /** Returns a copy with the given {@code _meta}. */
  public EmbeddedResource withMeta(Map<String, Object> meta) {
    return new EmbeddedResource(resource, annotations, meta);
  }
}
