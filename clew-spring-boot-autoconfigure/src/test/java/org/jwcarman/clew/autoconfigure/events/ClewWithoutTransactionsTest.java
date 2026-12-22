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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.events.published.Published;
import org.jwcarman.clew.engine.event.EventStore;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;

/**
 * Runs in the {@code without-transactions} surefire execution, whose test classpath has no {@code
 * spring-tx}. The default execution skips it.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewWithoutTransactionsTest {

  @Test
  void transaction_classes_are_absent() {
    assertThatThrownBy(() ->
            Class.forName("org.springframework.transaction.support.TransactionSynchronization"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void a_published_event_is_stored() {
    ClewTestRunners.applicationContext()
        .withConfiguration(
            AutoConfigurations.of(
                ClewEngineAutoConfiguration.class, ClewEventsAutoConfiguration.class))
        .withPropertyValues("clew.events.enabled=true")
        .withInitializer(context ->
            AutoConfigurationPackages.register(
                (BeanDefinitionRegistry) context, Published.class.getPackageName()))
        .run(context -> {
          assertThat(context).hasNotFailed();
          EventStore store = context.getBean(EventStore.class);
          String start = store.head("removed");

          context.publishEvent(new Published.Removed("r-1"));

          assertThat(store.read("removed", start, null, 10).events()).hasSize(1);
        });
  }
}
