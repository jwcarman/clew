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
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.model.Annotations;
import org.jwcarman.clew.model.Icon;

/**
 * Spec type {@code ResourceLink} (type {@code resource_link}).
 *
 * <p>Build one with {@link #of(String, String)} from the URI and the name; the optional fields come
 * from the {@code with} methods, which return a copy.
 */
@JsonInclude(Include.NON_NULL)
public record ResourceLink(
    String uri,
    String name,
    String title,
    String description,
    String mimeType,
    Annotations annotations,
    Long size,
    List<Icon> icons,
    @JsonProperty("_meta") Map<String, Object> meta)
    implements ContentBlock {

  /** Returns a link to the resource at {@code uri} called {@code name}, with nothing else set. */
  public static ResourceLink of(String uri, String name) {
    return new ResourceLink(uri, name, null, null, null, null, null, null, null);
  }

  /** Returns a copy with the given human-readable title. */
  public ResourceLink withTitle(String title) {
    return new ResourceLink(
        uri, name, title, description, mimeType, annotations, size, icons, meta);
  }

  /** Returns a copy with the given description. */
  public ResourceLink withDescription(String description) {
    return new ResourceLink(
        uri, name, title, description, mimeType, annotations, size, icons, meta);
  }

  /** Returns a copy with the given MIME type. */
  public ResourceLink withMimeType(String mimeType) {
    return new ResourceLink(
        uri, name, title, description, mimeType, annotations, size, icons, meta);
  }

  /** Returns a copy with the given annotations. */
  public ResourceLink withAnnotations(Annotations annotations) {
    return new ResourceLink(
        uri, name, title, description, mimeType, annotations, size, icons, meta);
  }

  /** Returns a copy with the given size of the raw resource content, in bytes. */
  public ResourceLink withSize(long size) {
    return new ResourceLink(
        uri, name, title, description, mimeType, annotations, size, icons, meta);
  }

  /** Returns a copy with the given icons. */
  public ResourceLink withIcons(List<Icon> icons) {
    return new ResourceLink(
        uri, name, title, description, mimeType, annotations, size, icons, meta);
  }

  /** Returns a copy with the given {@code _meta}. */
  public ResourceLink withMeta(Map<String, Object> meta) {
    return new ResourceLink(
        uri, name, title, description, mimeType, annotations, size, icons, meta);
  }
}
