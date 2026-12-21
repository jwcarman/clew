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
package org.jwcarman.clew.model.resource;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.model.apps.AppViewMeta;

/**
 * Spec type {@code BlobResourceContents}.
 *
 * <p>Build one with {@link #of(String, String)} from the URI and the blob; the MIME type and
 * metadata come from the {@code with} methods, which return a copy.
 */
@JsonInclude(Include.NON_NULL)
public record BlobResourceContents(
    String uri, String mimeType, String blob, @JsonProperty("_meta") Map<String, Object> meta)
    implements ResourceContents {

  /**
   * Returns base64 {@code blob} contents of the resource at {@code uri}, with no MIME type or
   * metadata.
   */
  public static BlobResourceContents of(String uri, String blob) {
    return new BlobResourceContents(uri, null, blob, null);
  }

  /** Returns a copy with the given MIME type. */
  public BlobResourceContents withMimeType(String mimeType) {
    return new BlobResourceContents(uri, mimeType, blob, meta);
  }

  /** Returns a copy with the given {@code _meta}. */
  public BlobResourceContents withMeta(Map<String, Object> meta) {
    return new BlobResourceContents(uri, mimeType, blob, meta);
  }

  /**
   * Returns a copy whose {@code _meta} is the existing {@code _meta}, if any, plus the key {@code
   * ui} set to {@code ui}; other keys are kept.
   *
   * @throws NullPointerException if {@code ui} is null
   */
  public BlobResourceContents withUi(AppViewMeta ui) {
    Objects.requireNonNull(ui, "ui");
    Map<String, Object> merged = meta == null ? new LinkedHashMap<>() : new LinkedHashMap<>(meta);
    merged.put("ui", ui);
    return new BlobResourceContents(uri, mimeType, blob, merged);
  }
}
