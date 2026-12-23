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

import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.engine.handler.internal.UserValues;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns what a resource method returned into its {@code resources/read} result. A {@link
 * ReadResourceResult} is sent as it is (a null {@code resultType} becomes {@code complete}); any
 * other value is wrapped in a complete, uncached, private result. The user's values inside (every
 * {@code _meta} value, in the result and its contents) are written to JSON trees by the binding
 * mapper.
 */
public final class ResourceResultMapper {

  private final UserValues values;
  private final FileReturnType<?> files;

  /** As {@link #ResourceResultMapper(ObjectMapper, FileReturnType)}, with no framework's files. */
  public ResourceResultMapper(ObjectMapper binding) {
    this(binding, FileReturnType.NONE);
  }

  /**
   * Creates a mapper whose user values inside the result are written by {@code binding}, and that
   * reads files of the type {@code files}.
   */
  public ResourceResultMapper(ObjectMapper binding, FileReturnType<?> files) {
    this.values = new UserValues(binding);
    this.files = Objects.requireNonNull(files, "files");
  }

  /**
   * Reads the file a resource method returned into a {@link ResourceFile}, or null if it does not
   * exist. Any other value is returned as it is. A file that cannot be read throws.
   */
  Object read(Object value) {
    return files.read(value);
  }

  /**
   * Maps a resource's non-null return value. A {@code String} becomes text contents and a {@code
   * byte[]} base64 blob contents, both at {@code uri} with {@code mimeType}. A {@link ResourceFile}
   * becomes its {@linkplain ResourceFile#contents contents}.
   *
   * @param uri the URI of the resource that was read
   * @param mimeType the resource's MIME type, or null for none
   * @throws IllegalArgumentException if the value is not of a type a resource may return
   * @throws ClassCastException if a list holds a value that is not {@link ResourceContents}
   */
  public ReadResourceResult map(Object value, String uri, String mimeType) {
    ReadResourceResult result = mapped(value, uri, mimeType);
    List<ResourceContents> contents =
        result.contents() == null
            ? null
            : result.contents().stream().map(values::contents).toList();
    return new ReadResourceResult(
        values.meta(result.meta()),
        result.resultType(),
        result.ttlMs(),
        result.cacheScope(),
        contents);
  }

  private static ReadResourceResult mapped(Object value, String uri, String mimeType) {
    return switch (value) {
      case ReadResourceResult result when result.resultType() == null ->
          new ReadResourceResult(
              result.meta(),
              ResultType.COMPLETE,
              result.ttlMs(),
              result.cacheScope(),
              result.contents());
      case ReadResourceResult result -> result;
      case ResourceContents contents -> ReadResourceResult.of(contents);
      case List<?> contents ->
          ReadResourceResult.of(contents.stream().map(ResourceContents.class::cast).toList());
      case ResourceFile file -> ReadResourceResult.of(file.contents(uri, mimeType));
      case String text ->
          ReadResourceResult.of(TextResourceContents.of(uri, text).withMimeType(mimeType));
      case byte[] bytes ->
          ReadResourceResult.of(
              BlobResourceContents.of(uri, Base64.getEncoder().encodeToString(bytes))
                  .withMimeType(mimeType));
      default ->
          throw new IllegalArgumentException(
              "A resource cannot return a " + value.getClass().getName());
    };
  }
}
