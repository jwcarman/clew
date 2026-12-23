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

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;

/**
 * A file served as a resource. The array is held as given: nothing copies it, so callers hand over
 * bytes they no longer change.
 *
 * @param name the file's name or path, whose extension gives its MIME type; null if it has none
 * @param content the raw bytes
 */
public record ResourceFile(String name, byte[] content) {

  /** Requires the bytes. */
  public ResourceFile {
    Objects.requireNonNull(content, "content");
  }

  /**
   * Returns the file's contents: text, unchanged, if the bytes are valid UTF-8, else a base64 blob.
   *
   * @param uri the URI the file is read at
   * @param mimeType the declared MIME type, or null to take it from the file's name
   */
  public ResourceContents contents(String uri, String mimeType) {
    String text = text();
    String type =
        mimeType != null
            ? mimeType
            : FileMimeTypes.of(Objects.requireNonNullElse(name, ""), text != null);
    return text != null
        ? new TextResourceContents(uri, type, text, null)
        : new BlobResourceContents(uri, type, Base64.getEncoder().encodeToString(content), null);
  }

  /** Decodes the bytes as strict UTF-8, or returns null if they are not valid UTF-8. */
  private String text() {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(content))
          .toString();
    } catch (CharacterCodingException _) {
      return null;
    }
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof ResourceFile(String otherName, byte[] otherContent)
        && Objects.equals(name, otherName)
        && Arrays.equals(content, otherContent);
  }

  @Override
  public int hashCode() {
    return 31 * Objects.hashCode(name) + Arrays.hashCode(content);
  }

  @Override
  public String toString() {
    return "ResourceFile[name=" + name + ", " + content.length + " bytes]";
  }
}
