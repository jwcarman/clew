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

package org.jwcarman.clew.engine.handler.internal;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.content.AudioContent;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.EmbeddedResource;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.ResourceLink;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Writes the user's values inside a {@code clew-model} record a handler returned ({@code _meta}
 * values, a tool's structured content) to JSON trees with the binding mapper, so clew's wire
 * mapper, which later writes the record, never serializes a user type. A {@link JsonNode} is
 * already JSON and is kept as it is; so is null.
 *
 * <p>clew's own wire types inside {@code _meta} stay clew's: an {@link AppViewMeta} is kept as it
 * is, so the wire mapper writes it with the names the MCP Apps spec fixes, whatever naming the
 * application's mapper uses.
 */
public final class UserValues {

  private final ObjectMapper binding;

  /** Creates a normaliser that writes user values with {@code binding}. */
  public UserValues(ObjectMapper binding) {
    this.binding = Objects.requireNonNull(binding, "binding");
  }

  /**
   * Returns {@code value} as JSON: null, a {@link JsonNode} and an {@link AppViewMeta} unchanged,
   * anything else as the tree the binding mapper writes.
   */
  public Object value(Object value) {
    return value == null || value instanceof JsonNode || value instanceof AppViewMeta
        ? value
        : binding.valueToTree(value);
  }

  /**
   * Returns {@code meta} with each value written by {@link #value}; keys and order unchanged. A
   * null {@code meta} is an absent {@code _meta}, which stays absent rather than becoming an empty
   * object on the wire.
   */
  public Map<String, Object> meta(Map<String, Object> meta) {
    return meta == null ? null : written(meta);
  }

  private Map<String, Object> written(Map<String, Object> meta) {
    Map<String, Object> json = new LinkedHashMap<>();
    meta.forEach((key, value) -> json.put(key, value(value)));
    return Collections.unmodifiableMap(json);
  }

  /**
   * Returns {@code block} (null stays null) with its {@code _meta}, and any embedded contents',
   * normalised.
   */
  public ContentBlock content(ContentBlock block) {
    return switch (block) {
      case null -> null;
      case TextContent text -> text.withMeta(meta(text.meta()));
      case ImageContent image -> image.withMeta(meta(image.meta()));
      case AudioContent audio -> audio.withMeta(meta(audio.meta()));
      case ResourceLink link -> link.withMeta(meta(link.meta()));
      case EmbeddedResource embedded ->
          new EmbeddedResource(
              contents(embedded.resource()), embedded.annotations(), meta(embedded.meta()));
    };
  }

  /** Returns {@code contents} (null stays null) with its {@code _meta} normalised. */
  public ResourceContents contents(ResourceContents contents) {
    return switch (contents) {
      case null -> null;
      case TextResourceContents text -> text.withMeta(meta(text.meta()));
      case BlobResourceContents blob -> blob.withMeta(meta(blob.meta()));
    };
  }
}
