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
package org.jwcarman.clew.model.apps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AppViewMetaTest {

  private static final JsonMapper WIRE = JsonMapper.builder().build();

  @Nested
  class Serialization {

    @Test
    void writes_every_field_in_spec_names() {
      var meta =
          new AppViewMeta(
              new AppViewMeta.Csp(
                  List.of("https://api.example.com"),
                  List.of("https://cdn.example.com"),
                  List.of(),
                  null),
              Set.of(AppPermission.CLIPBOARD_WRITE),
              "abc.claudemcpcontent.com",
              true);
      assertThat(WIRE.writeValueAsString(meta))
          .isEqualTo(
              "{\"csp\":{\"connectDomains\":[\"https://api.example.com\"],"
                  + "\"resourceDomains\":[\"https://cdn.example.com\"]},"
                  + "\"permissions\":{\"clipboardWrite\":{}},"
                  + "\"domain\":\"abc.claudemcpcontent.com\",\"prefersBorder\":true}");
    }

    @Test
    void omits_unset_fields() {
      assertThat(WIRE.writeValueAsString(AppViewMeta.empty())).isEqualTo("{}");
    }

    @Test
    void omits_an_empty_permission_set() {
      var meta = new AppViewMeta(null, Set.of(), null, null);
      assertThat(WIRE.writeValueAsString(meta)).isEqualTo("{}");
    }

    @Test
    void writes_permissions_in_declaration_order() {
      var meta = new AppViewMeta(null, Set.copyOf(List.of(AppPermission.values())), null, null);
      assertThat(WIRE.writeValueAsString(meta))
          .isEqualTo(
              "{\"permissions\":{\"camera\":{},\"microphone\":{},\"geolocation\":{},"
                  + "\"clipboardWrite\":{}}}");
    }

    @Test
    void writes_every_csp_list() {
      var csp = new AppViewMeta.Csp(List.of("a"), List.of("b"), List.of("c"), List.of("d"));
      assertThat(WIRE.writeValueAsString(csp))
          .isEqualTo(
              "{\"connectDomains\":[\"a\"],\"resourceDomains\":[\"b\"],"
                  + "\"frameDomains\":[\"c\"],\"baseUriDomains\":[\"d\"]}");
    }
  }

  @Nested
  class Emptiness {

    @Test
    void empty_is_empty() {
      assertThat(AppViewMeta.empty().isEmpty()).isTrue();
    }

    @Test
    void an_empty_permission_set_alone_is_empty() {
      assertThat(new AppViewMeta(null, Set.of(), null, null).isEmpty()).isTrue();
    }

    @Test
    void any_field_makes_it_non_empty() {
      assertThat(new AppViewMeta(null, null, null, false).isEmpty()).isFalse();
      assertThat(new AppViewMeta(null, null, "d", null).isEmpty()).isFalse();
      assertThat(new AppViewMeta(null, Set.of(AppPermission.CAMERA), null, null).isEmpty())
          .isFalse();
      assertThat(
              new AppViewMeta(new AppViewMeta.Csp(List.of("a"), null, null, null), null, null, null)
                  .isEmpty())
          .isFalse();
    }
  }

  @Nested
  class WithUi {

    @Test
    void text_keeps_existing_meta_keys() {
      var item =
          TextResourceContents.of("ui://a", "<!doctype html>")
              .withMeta(Map.of("k", "v"))
              .withUi(new AppViewMeta(null, null, null, true));
      assertThat(WIRE.valueToTree(item).get("_meta"))
          .hasToString("{\"k\":\"v\",\"ui\":{\"prefersBorder\":true}}");
    }

    @Test
    void text_without_meta_gets_only_ui() {
      var item =
          TextResourceContents.of("ui://a", "x").withUi(new AppViewMeta(null, null, "d", null));
      assertThat(WIRE.valueToTree(item).get("_meta")).hasToString("{\"ui\":{\"domain\":\"d\"}}");
    }

    @Test
    void text_replaces_an_existing_ui_key() {
      var item =
          TextResourceContents.of("ui://a", "x")
              .withMeta(Map.of("ui", "old"))
              .withUi(new AppViewMeta(null, null, "d", null));
      assertThat(WIRE.valueToTree(item).get("_meta")).hasToString("{\"ui\":{\"domain\":\"d\"}}");
    }

    @Test
    void blob_keeps_existing_meta_keys() {
      var item =
          BlobResourceContents.of("ui://a", "AAAA")
              .withMeta(Map.of("k", "v"))
              .withUi(new AppViewMeta(null, null, null, true));
      assertThat(WIRE.valueToTree(item).get("_meta"))
          .hasToString("{\"k\":\"v\",\"ui\":{\"prefersBorder\":true}}");
    }

    @Test
    void blob_without_meta_gets_only_ui() {
      var item =
          BlobResourceContents.of("ui://a", "AAAA").withUi(new AppViewMeta(null, null, "d", null));
      assertThat(WIRE.valueToTree(item).get("_meta")).hasToString("{\"ui\":{\"domain\":\"d\"}}");
    }

    @Test
    void a_null_ui_is_refused() {
      var text = TextResourceContents.of("ui://a", "x");
      var blob = BlobResourceContents.of("ui://a", "AAAA");

      assertThatNullPointerException().isThrownBy(() -> text.withUi(null)).withMessage("ui");
      assertThatNullPointerException().isThrownBy(() -> blob.withUi(null)).withMessage("ui");
    }
  }
}
