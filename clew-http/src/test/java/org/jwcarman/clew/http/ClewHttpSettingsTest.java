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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpSettingsTest {

  @Test
  void defaults_to_the_mcp_path_and_no_allowed_origins() {
    ClewHttpSettings settings = ClewHttpSettings.defaults();

    assertThat(settings.path()).isEqualTo("/mcp");
    assertThat(settings.allowedOrigins()).isEmpty();
  }

  @Test
  void a_missing_path_falls_back_to_the_default() {
    assertThat(new ClewHttpSettings(null, List.of()).path()).isEqualTo("/mcp");
  }

  @Test
  void a_missing_origin_list_is_empty() {
    assertThat(new ClewHttpSettings("/x", null).allowedOrigins()).isEmpty();
  }

  @Test
  void the_origin_list_is_copied() {
    List<String> origins = new ArrayList<>(List.of("https://a.example"));
    ClewHttpSettings settings = new ClewHttpSettings("/x", origins);
    origins.add("https://b.example");

    assertThat(settings.allowedOrigins()).containsExactly("https://a.example");
  }
}
