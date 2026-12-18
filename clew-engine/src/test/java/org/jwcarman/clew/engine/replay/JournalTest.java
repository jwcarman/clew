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
package org.jwcarman.clew.engine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JournalTest {

  private final JsonMapper wire = JsonMapper.builder().build();

  private JsonNode tree(String text) {
    return wire.readTree(text);
  }

  private static JournalEntry step(int position, String name, JsonNode value) {
    return new JournalEntry(position, Kind.STEP, name, "fp-" + name, value);
  }

  private static JournalEntry elicit(int position, String name, JsonNode value) {
    return new JournalEntry(position, Kind.ELICIT, name, "fp-" + name, value);
  }

  private Journal sample() {
    return Journal.empty()
        .append(step(0, "lookup", tree("{\"id\":7,\"tags\":[\"a\",\"b\"]}")))
        .append(step(1, "nothing", JsonNodeFactory.instance.nullNode()))
        .append(elicit(2, "confirm", tree("{\"action\":\"accept\",\"content\":{\"ok\":true}}")))
        .append(elicit(3, "address", null));
  }

  @Nested
  class Building {

    @Test
    void an_empty_journal_has_no_entries() {
      Journal journal = Journal.empty();

      assertThat(journal.size()).isZero();
      assertThat(journal.at(0)).isEmpty();
      assertThat(journal.pending()).isEmpty();
    }

    @Test
    void append_returns_a_new_journal_and_leaves_the_original_alone() {
      Journal empty = Journal.empty();
      Journal one = empty.append(step(0, "lookup", tree("1")));

      assertThat(empty.size()).isZero();
      assertThat(one.size()).isOne();
      assertThat(one.at(0)).contains(step(0, "lookup", tree("1")));
    }

    @Test
    void append_at_the_wrong_position_fails() {
      Journal journal = Journal.empty();
      JournalEntry entry = step(1, "lookup", tree("1"));

      assertThatThrownBy(() -> journal.append(entry))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("position 1")
          .hasMessageContaining("expected 0");
    }

    @Test
    void append_after_pending_fails() {
      Journal journal = Journal.empty().append(elicit(0, "ask", null));
      JournalEntry entry = step(1, "lookup", tree("1"));

      assertThatThrownBy(() -> journal.append(entry))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining("pending");
    }

    @Test
    void the_last_unanswered_elicit_is_pending() {
      Journal journal = sample();

      assertThat(journal.pending()).contains(elicit(3, "address", null));
      assertThat(journal.at(3).orElseThrow().pending()).isTrue();
      assertThat(journal.at(2).orElseThrow().pending()).isFalse();
      assertThat(journal.at(1).orElseThrow().pending()).isFalse();
    }

    @Test
    void at_outside_the_journal_is_empty() {
      Journal journal = sample();

      assertThat(journal.at(-1)).isEmpty();
      assertThat(journal.at(4)).isEmpty();
    }
  }

  @Nested
  class Answering {

    @Test
    void answer_fills_the_pending_entry() {
      JsonNode answer = tree("{\"action\":\"accept\",\"content\":{\"city\":\"Dayton\"}}");

      Journal answered = sample().answer(answer);

      assertThat(answered.size()).isEqualTo(4);
      assertThat(answered.pending()).isEmpty();
      assertThat(answered.at(3)).contains(elicit(3, "address", answer));
      assertThat(sample().pending()).isPresent();
    }

    @Test
    void answer_without_a_pending_entry_fails() {
      Journal journal = Journal.empty().append(step(0, "lookup", tree("1")));
      JsonNode answer = tree("{}");

      assertThatThrownBy(() -> journal.answer(answer))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining("pending");
    }

    @Test
    void with_value_keeps_everything_else() {
      JournalEntry entry = elicit(4, "ask", null);
      JsonNode value = tree("{\"action\":\"decline\"}");

      assertThat(entry.withValue(value))
          .isEqualTo(new JournalEntry(4, Kind.ELICIT, "ask", "fp-ask", value));
    }
  }

  @Nested
  class Entries {

    @Test
    void a_step_without_a_value_is_rejected() {
      assertThatThrownBy(() -> new JournalEntry(0, Kind.STEP, "lookup", "fp", null))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("step");
    }

    @Test
    void a_negative_position_is_rejected() {
      JsonNode value = tree("1");

      assertThatThrownBy(() -> new JournalEntry(-1, Kind.STEP, "lookup", "fp", value))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("position");
    }

    @Test
    void kinds_have_spec_wire_names() {
      assertThat(Kind.STEP.wireName()).isEqualTo("step");
      assertThat(Kind.ELICIT.wireName()).isEqualTo("elicit");
    }
  }

  @Nested
  class Equality {

    @Test
    void journals_with_the_same_entries_are_equal() {
      assertThat(sample()).isEqualTo(sample()).hasSameHashCodeAs(sample());
    }

    @Test
    void journals_with_different_entries_differ() {
      Journal answered = sample().answer(tree("{\"action\":\"cancel\"}"));

      assertThat(answered).isNotEqualTo(sample());
      Object notAJournal = "[]";
      assertThat(Journal.empty()).isNotEqualTo(sample()).isNotEqualTo(notAJournal);
    }

    @Test
    void to_string_lists_the_entries() {
      assertThat(Journal.empty()).hasToString("Journal[]");
      assertThat(sample().toString()).startsWith("Journal[JournalEntry[position=0, kind=STEP");
    }
  }

  @Nested
  class To_json {

    @Test
    void entries_are_written_as_k_n_f_v_objects() {
      ArrayNode array = sample().toJson(wire);

      assertThat(array.get(0))
          .isEqualTo(
              tree(
                  "{\"k\":\"step\",\"n\":\"lookup\",\"f\":\"fp-lookup\",\"v\":{\"id\":7,\"tags\":[\"a\",\"b\"]}}"));
      assertThat(array.get(1))
          .isEqualTo(tree("{\"k\":\"step\",\"n\":\"nothing\",\"f\":\"fp-nothing\",\"v\":null}"));
      assertThat(array.get(2).get("k").asString()).isEqualTo("elicit");
    }

    @Test
    void pending_entry_omits_v() {
      ArrayNode array = sample().toJson(wire);

      assertThat(array.get(3))
          .isEqualTo(tree("{\"k\":\"elicit\",\"n\":\"address\",\"f\":\"fp-address\"}"));
      assertThat(array.get(3).has("v")).isFalse();
    }

    @Test
    void round_trips_through_json() {
      Journal journal = sample();

      Journal copy = Journal.fromJson(tree(wire.writeValueAsString(journal.toJson(wire))));

      assertThat(copy).isEqualTo(journal);
      assertThat(copy.at(1).orElseThrow().value().isNull()).isTrue();
    }

    @Test
    void position_is_the_array_index() {
      Journal journal =
          Journal.fromJson(
              tree(
                  "[{\"k\":\"step\",\"n\":\"a\",\"f\":\"f1\",\"v\":1},"
                      + "{\"k\":\"elicit\",\"n\":\"b\",\"f\":\"f2\",\"v\":{}},"
                      + "{\"k\":\"step\",\"n\":\"c\",\"f\":\"f3\",\"v\":3}]"));

      assertThat(journal.at(0).orElseThrow().position()).isZero();
      assertThat(journal.at(1).orElseThrow().position()).isOne();
      assertThat(journal.at(2).orElseThrow().position()).isEqualTo(2);
      assertThat(journal.at(2).orElseThrow().name()).isEqualTo("c");
    }

    @Test
    void encoded_size_counts_utf8_bytes() {
      Journal journal = Journal.empty().append(step(0, "s", tree("\"é\"")));
      String text = wire.writeValueAsString(journal.toJson(wire));

      assertThat(journal.encodedSize(wire))
          .isEqualTo(text.getBytes(StandardCharsets.UTF_8).length)
          .isEqualTo(text.length() + 1);
    }
  }

  @Nested
  class From_json_rejects {

    @Test
    void from_json_rejects_a_non_array() {
      JsonNode node = tree("{\"k\":\"step\"}");

      assertThatThrownBy(() -> Journal.fromJson(node))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("array");
    }

    @Test
    void from_json_rejects_a_non_object_entry() {
      JsonNode node = tree("[\"step\"]");

      assertThatThrownBy(() -> Journal.fromJson(node))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Journal entry 0 is not an object");
    }

    @Test
    void from_json_rejects_unknown_kind() {
      JsonNode node = tree("[{\"k\":\"sample\",\"n\":\"a\",\"f\":\"f\",\"v\":1}]");

      assertThatThrownBy(() -> Journal.fromJson(node))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("entry 0")
          .hasMessageContaining("kind");
    }

    @Test
    void from_json_rejects_missing_name_or_fingerprint() {
      JsonNode noName = tree("[{\"k\":\"step\",\"f\":\"f\",\"v\":1}]");
      JsonNode noFingerprint = tree("[{\"k\":\"step\",\"n\":\"a\",\"v\":1}]");
      JsonNode numericName = tree("[{\"k\":\"step\",\"n\":5,\"f\":\"f\",\"v\":1}]");

      assertThatThrownBy(() -> Journal.fromJson(noName))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("\"n\"");
      assertThatThrownBy(() -> Journal.fromJson(noFingerprint))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("\"f\"");
      assertThatThrownBy(() -> Journal.fromJson(numericName))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("\"n\"");
    }

    @Test
    void from_json_rejects_value_missing_before_the_end() {
      JsonNode node =
          tree(
              "[{\"k\":\"step\",\"n\":\"a\",\"f\":\"f1\"},"
                  + "{\"k\":\"step\",\"n\":\"b\",\"f\":\"f2\",\"v\":2}]");

      assertThatThrownBy(() -> Journal.fromJson(node))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("entry 0");
    }

    @Test
    void from_json_rejects_pending_not_last() {
      JsonNode node =
          tree(
              "[{\"k\":\"elicit\",\"n\":\"a\",\"f\":\"f1\"},"
                  + "{\"k\":\"step\",\"n\":\"b\",\"f\":\"f2\",\"v\":2}]");

      assertThatThrownBy(() -> Journal.fromJson(node))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("entry 0")
          .hasMessageContaining("pending");
    }

    @Test
    void from_json_rejects_a_pending_step() {
      JsonNode node =
          tree(
              "[{\"k\":\"step\",\"n\":\"a\",\"f\":\"f1\",\"v\":1},"
                  + "{\"k\":\"step\",\"n\":\"b\",\"f\":\"f2\"}]");

      assertThatThrownBy(() -> Journal.fromJson(node))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("entry 1");
    }
  }

  @Nested
  class Encoded_size {

    /** A value that counts how often it is written. */
    static final class Counted {
      private final AtomicInteger writes;

      Counted(AtomicInteger writes) {
        this.writes = writes;
      }

      public int getValue() {
        return writes.incrementAndGet();
      }
    }

    private int written(Journal journal) {
      return wire.writeValueAsBytes(journal.toJson(wire)).length;
    }

    @Test
    void encoded_size_is_tracked_incrementally() {
      Journal journal = Journal.empty();
      assertThat(journal.encodedSize(wire)).isEqualTo(written(journal)).isEqualTo(2);

      journal = journal.append(step(0, "lookup", tree("{\"id\":7,\"name\":\"é\"}")));
      assertThat(journal.encodedSize(wire)).isEqualTo(written(journal));
      journal = journal.append(elicit(1, "confirm", null));
      assertThat(journal.encodedSize(wire)).isEqualTo(written(journal));
      journal = journal.answer(tree("{\"action\":\"accept\",\"content\":{\"ok\":true}}"));
      assertThat(journal.encodedSize(wire))
          .isEqualTo(written(journal))
          .isEqualTo(journal.toJson(wire).toString().getBytes(StandardCharsets.UTF_8).length);
      journal = journal.append(step(2, "nothing", JsonNodeFactory.instance.nullNode()));
      assertThat(journal.encodedSize(wire)).isEqualTo(written(journal));
    }

    @Test
    void appends_and_answers_before_a_size_is_asked_for_are_counted() {
      Journal journal =
          Journal.empty()
              .append(step(0, "a", tree("1")))
              .append(elicit(1, "b", null))
              .answer(tree("{\"action\":\"decline\"}"))
              .append(elicit(2, "c", null));

      assertThat(journal.encodedSize(wire)).isEqualTo(written(journal));
    }

    @Test
    void a_journal_read_from_json_is_sized_like_one_built_by_appending() {
      Journal journal = sample();
      Journal read = Journal.fromJson(journal.toJson(wire));

      assertThat(read.encodedSize(wire)).isEqualTo(written(journal));
      assertThat(read.answer(tree("{\"action\":\"cancel\"}")).encodedSize(wire))
          .isEqualTo(written(journal.answer(tree("{\"action\":\"cancel\"}"))));
    }

    @Test
    void earlier_entries_are_not_written_again() {
      AtomicInteger writes = new AtomicInteger();
      Journal journal =
          Journal.empty()
              .append(step(0, "counted", JsonNodeFactory.instance.pojoNode(new Counted(writes))));
      journal.encodedSize(wire);
      int afterFirst = writes.get();

      for (int position = 1; position <= 10; position++) {
        journal = journal.append(step(position, "s" + position, tree("1")));
        journal.encodedSize(wire);
      }
      journal = journal.append(elicit(11, "e", null));
      journal.encodedSize(wire);
      journal = journal.answer(tree("{\"action\":\"decline\"}"));
      journal.encodedSize(wire);

      assertThat(afterFirst).isOne();
      assertThat(writes).hasValue(1);
    }

    @Test
    void entry_trees_are_built_once_and_answers_get_new_ones() {
      Journal one = Journal.empty().append(step(0, "a", tree("1")));
      Journal pending = one.append(elicit(1, "b", null));
      Journal answered = pending.answer(tree("{\"action\":\"decline\"}"));
      ArrayNode before = pending.toJson(wire);
      ArrayNode after = answered.toJson(wire);

      assertThat(one.toJson(wire).get(0)).isSameAs(after.get(0)).isSameAs(before.get(0));
      assertThat(after.get(1)).isNotSameAs(before.get(1));
      assertThat(before.get(1).has("v")).isFalse();
      assertThat(after.get(1).get("v")).isEqualTo(tree("{\"action\":\"decline\"}"));
      assertThat(before).isNotSameAs(pending.toJson(wire));
    }
  }
}
