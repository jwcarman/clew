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

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceFileTest {

  private static final String URI = "test://file";

  private static final byte[] BINARY = {(byte) 0x89, 'P', 'N', 'G', (byte) 0xff};

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  @Nested
  class Contents {

    @Test
    void of_valid_utf_8_are_text_unchanged() {
      assertThat(new ResourceFile("notes.md", utf8("\uFEFFcafé\r\n")).contents(URI, null))
          .isEqualTo(new TextResourceContents(URI, "text/markdown", "\uFEFFcafé\r\n", null));
    }

    @Test
    void of_anything_else_are_a_base64_blob() {
      assertThat(new ResourceFile("logo.png", BINARY).contents(URI, null))
          .isEqualTo(
              new BlobResourceContents(
                  URI, "image/png", Base64.getEncoder().encodeToString(BINARY), null));
    }

    @Test
    void of_an_empty_file_are_empty_text() {
      assertThat(new ResourceFile("empty.txt", new byte[0]).contents(URI, null))
          .isEqualTo(new TextResourceContents(URI, "text/plain", "", null));
    }

    @Test
    void keep_a_declared_mime_type_over_the_names() {
      assertThat(new ResourceFile("notes.md", utf8("a")).contents(URI, "text/plain"))
          .isEqualTo(new TextResourceContents(URI, "text/plain", "a", null));
    }

    @Test
    void of_a_file_without_a_name_take_their_type_from_the_bytes() {
      assertThat(new ResourceFile(null, utf8("a")).contents(URI, null))
          .isEqualTo(new TextResourceContents(URI, "text/plain", "a", null));
      assertThat(new ResourceFile(null, BINARY).contents(URI, null))
          .isEqualTo(
              new BlobResourceContents(
                  URI,
                  "application/octet-stream",
                  Base64.getEncoder().encodeToString(BINARY),
                  null));
    }
  }

  @Nested
  class Equality {

    @Test
    void compares_the_bytes_and_the_name() {
      ResourceFile file = new ResourceFile("a.txt", utf8("a"));

      assertThat(file)
          .isEqualTo(new ResourceFile("a.txt", utf8("a")))
          .hasSameHashCodeAs(new ResourceFile("a.txt", utf8("a")))
          .isNotEqualTo(new ResourceFile("a.txt", utf8("b")))
          .isNotEqualTo(new ResourceFile("b.txt", utf8("a")))
          .isNotEqualTo(new ResourceFile(null, utf8("a")));
      assertThat(new ResourceFile(null, utf8("a")))
          .isEqualTo(new ResourceFile(null, utf8("a")))
          .hasSameHashCodeAs(new ResourceFile(null, utf8("a")));
    }

    @Test
    void its_text_shows_the_size_not_the_bytes() {
      assertThat(new ResourceFile("a.txt", utf8("secret")))
          .hasToString("ResourceFile[name=a.txt, 6 bytes]");
    }
  }
}
