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
package org.jwcarman.clew.engine.apps;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.apps.AppViewMeta;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AppViewsTest {

  @Nested
  class None {

    @Test
    void has_nothing_and_lists_filtered() {
      AppViews none = AppViews.none();

      assertThat(none.isEmpty()).isTrue();
      assertThat(none.listing()).isEqualTo(AppListing.FILTERED);
      assertThat(none.meta("ui://weather")).isEmpty();
    }

    @Test
    void serves_a_view_under_its_own_uri() {
      assertThat(AppViews.none().servedUri("ui://weather")).isEqualTo("ui://weather");
    }
  }

  @Nested
  class With_views {

    private final AppViewMeta meta = new AppViewMeta(null, null, "example.com", null);
    private final AppViews views =
        new AppViews(
            AppListing.ALL,
            Map.of("ui://weather", "ui://weather?v=0123456789ab"),
            Map.of("ui://weather", meta));

    @Test
    void reports_its_listing() {
      assertThat(views.listing()).isEqualTo(AppListing.ALL);
    }

    @Test
    void is_not_empty() {
      assertThat(views.isEmpty()).isFalse();
    }

    @Test
    void maps_a_plain_uri_to_the_one_it_is_served_under() {
      assertThat(views.servedUri("ui://weather")).isEqualTo("ui://weather?v=0123456789ab");
    }

    @Test
    void serves_an_unknown_uri_as_it_is() {
      assertThat(views.servedUri("ui://other")).isEqualTo("ui://other");
    }

    @Test
    void finds_the_metadata_of_a_view() {
      assertThat(views.meta("ui://weather")).contains(meta);
      assertThat(views.meta("ui://other")).isEmpty();
    }

    @Test
    void copies_its_maps() {
      Map<String, String> served = new HashMap<>();
      AppViews copied = new AppViews(AppListing.ALL, served, Map.of());
      served.put("ui://late", "ui://late?v=1");

      assertThat(copied.servedUri("ui://late")).isEqualTo("ui://late");
    }
  }
}
