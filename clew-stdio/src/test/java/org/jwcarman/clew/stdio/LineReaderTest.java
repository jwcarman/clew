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
package org.jwcarman.clew.stdio;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.stdio.LineReader.End;
import org.jwcarman.clew.stdio.LineReader.Line;
import org.jwcarman.clew.stdio.LineReader.Message;
import org.jwcarman.clew.stdio.LineReader.Oversized;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LineReaderTest {

  private static LineReader reader(String text, int max) {
    return new LineReader(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), max);
  }

  private static String text(Line line) {
    assertThat(line).isInstanceOf(Message.class);
    return new String(((Message) line).bytes(), StandardCharsets.UTF_8);
  }

  @Nested
  class Lines {

    @Test
    void lf_and_crlf_both_end_a_line() throws IOException {
      LineReader reader = reader("one\ntwo\r\nthree\n", 100);

      assertThat(text(reader.next())).isEqualTo("one");
      assertThat(text(reader.next())).isEqualTo("two");
      assertThat(text(reader.next())).isEqualTo("three");
      assertThat(reader.next()).isInstanceOf(End.class);
      assertThat(reader.next()).isInstanceOf(End.class);
    }

    @Test
    void a_last_line_without_a_newline_is_a_line() throws IOException {
      LineReader reader = reader("one\ntwo", 100);

      assertThat(text(reader.next())).isEqualTo("one");
      assertThat(text(reader.next())).isEqualTo("two");
      assertThat(reader.next()).isInstanceOf(End.class);
    }

    @Test
    void an_empty_line_is_empty() throws IOException {
      assertThat(text(reader("\n", 100).next())).isEmpty();
    }

    @Test
    void empty_input_ends_at_once() throws IOException {
      assertThat(reader("", 100).next()).isInstanceOf(End.class);
    }

    @Test
    void a_line_longer_than_the_read_buffer_is_read_whole() throws IOException {
      String long_ = "y".repeat(50_000);

      assertThat(text(reader(long_ + "\nnext\n", 100_000).next())).isEqualTo(long_);
    }

    @Test
    void utf8_bytes_pass_through_unchanged() throws IOException {
      assertThat(text(reader("héllo, 世界\n", 100).next())).isEqualTo("héllo, 世界");
    }
  }

  @Nested
  class Limit {

    @Test
    void a_line_of_exactly_the_limit_is_accepted() throws IOException {
      assertThat(text(reader("12345\n", 5).next())).isEqualTo("12345");
    }

    @Test
    void the_carriage_return_does_not_count() throws IOException {
      assertThat(text(reader("12345\r\n", 5).next())).isEqualTo("12345");
    }

    @Test
    void one_byte_over_is_oversized() throws IOException {
      LineReader reader = reader("123456\nok\n", 5);

      assertThat(reader.next()).isInstanceOf(Oversized.class);
      assertThat(text(reader.next())).isEqualTo("ok");
    }

    @Test
    void a_long_line_across_many_reads_is_skipped_and_the_next_is_read() throws IOException {
      LineReader reader = reader("z".repeat(100_000) + "\nok\n", 10);

      assertThat(reader.next()).isInstanceOf(Oversized.class);
      assertThat(text(reader.next())).isEqualTo("ok");
      assertThat(reader.next()).isInstanceOf(End.class);
    }

    @Test
    void an_oversized_last_line_without_a_newline_is_oversized() throws IOException {
      LineReader reader = reader("z".repeat(20_000), 10);

      assertThat(reader.next()).isInstanceOf(Oversized.class);
      assertThat(reader.next()).isInstanceOf(End.class);
    }
  }

  @Nested
  class MessageValue {

    @Test
    void equality_and_hash_follow_the_content_of_the_bytes() {
      Message one = new Message(new byte[] {1, 2});

      assertThat(one)
          .isEqualTo(new Message(new byte[] {1, 2}))
          .hasSameHashCodeAs(new Message(new byte[] {1, 2}))
          .isNotEqualTo(new Message(new byte[] {1, 3}))
          .isNotEqualTo("not a message");
    }

    @Test
    void to_string_shows_the_bytes() {
      assertThat(new Message(new byte[] {1, 2})).hasToString("Message[1, 2]");
    }
  }
}
