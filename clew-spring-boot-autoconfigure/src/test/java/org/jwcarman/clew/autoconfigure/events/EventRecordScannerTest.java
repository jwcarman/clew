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
package org.jwcarman.clew.autoconfigure.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.events.app.IncidentOpened;
import org.jwcarman.clew.autoconfigure.events.broken.NotARecord;
import org.jwcarman.clew.autoconfigure.events.elsewhere.Elsewhere;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventRecordScannerTest {

  private static final String APP = IncidentOpened.class.getPackageName();

  private final DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();

  @Test
  void records_outside_the_app_packages_are_not_found() {
    AutoConfigurationPackages.register(beanFactory, APP);

    assertThat(EventRecordScanner.scan(beanFactory))
        .extracting(Class::getName)
        .containsExactly(APP + ".IncidentOpened", APP + ".Orders$OrderShipped");
  }

  @Test
  void a_type_in_overlapping_packages_is_found_once() {
    AutoConfigurationPackages.register(beanFactory, APP, getClass().getPackageName());

    assertThat(EventRecordScanner.scan(beanFactory))
        .doesNotHaveDuplicates()
        .contains(IncidentOpened.class, Elsewhere.class);
  }

  @Test
  void an_annotated_type_that_is_no_record_is_found_so_that_it_can_be_refused() {
    AutoConfigurationPackages.register(beanFactory, NotARecord.class.getPackageName());

    assertThat(EventRecordScanner.scan(beanFactory)).containsExactly(NotARecord.class);
  }

  @Test
  void without_auto_configuration_packages_nothing_is_found() {
    assertThat(EventRecordScanner.scan(beanFactory)).isEmpty();
  }

  @Test
  void types_recorded_at_build_time_are_used_without_a_scan() {
    AutoConfigurationPackages.register(beanFactory, APP);
    beanFactory.registerSingleton(
        RecordedEvents.BEAN_NAME, new RecordedEvents(List.of(Elsewhere.class.getName())));

    assertThat(EventRecordScanner.scan(beanFactory)).containsExactly(Elsewhere.class);
  }
}
