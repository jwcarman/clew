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
package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.actuate.AuditingObservationHandler;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.boot.actuate.autoconfigure.audit.AuditAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewActuatorAutoConfigurationTest {

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  AuditAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class,
                  ClewActuatorAutoConfiguration.class));

  @Nested
  class Audit {

    @Test
    void a_repository_registers_the_audit_handler() {
      runner
          .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
          .run(context -> assertThat(context).hasSingleBean(AuditingObservationHandler.class));
    }

    @Test
    void no_repository_means_no_audit_handler() {
      runner.run(context -> assertThat(context).doesNotHaveBean(AuditingObservationHandler.class));
    }

    @Test
    void the_audit_handler_is_the_only_bean_it_adds() {
      ApplicationContextRunner without =
          ClewTestRunners.applicationContext()
              .withConfiguration(
                  AutoConfigurations.of(
                      AuditAutoConfiguration.class, ClewEngineAutoConfiguration.class))
              .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new);
      Set<String> before = new HashSet<>();
      without.run(context -> before.addAll(Arrays.asList(context.getBeanDefinitionNames())));

      runner
          .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
          .run(context -> {
            Set<String> added = new HashSet<>(Arrays.asList(context.getBeanDefinitionNames()));
            added.removeAll(before);
            assertThat(added)
                .containsExactlyInAnyOrder(
                    ClewActuatorAutoConfiguration.class.getName(),
                    "clewAuditingObservationHandler");
          });
    }

    @Test
    void the_audit_handler_registers_without_a_web_server() {
      // A plain, non-web context, as an application serving stdio has.
      new ApplicationContextRunner()
          .withPropertyValues("clew.tasks.store=memory", "spring.main.web-application-type=none")
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewActuatorAutoConfiguration.class))
          .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
          .run(context -> assertThat(context).hasSingleBean(AuditingObservationHandler.class));
    }

    @Test
    void boots_auditevents_property_turns_it_off() {
      runner
          .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
          .withPropertyValues("management.auditevents.enabled=false")
          .run(context -> assertThat(context).doesNotHaveBean(AuditingObservationHandler.class));
    }
  }

  @Nested
  class Application_beans {

    @Test
    void an_application_audit_handler_is_the_only_one() {
      runner
          .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
          .withBean(
              "ownAuditing",
              AuditingObservationHandler.class,
              () -> new AuditingObservationHandler(_ -> {}))
          .run(context -> {
            assertThat(context).hasSingleBean(AuditingObservationHandler.class);
            assertThat(context.getBeansOfType(AuditingObservationHandler.class))
                .containsOnlyKeys("ownAuditing");
          });
    }
  }

  @Test
  void without_actuator_nothing_is_registered() {
    runner
        .withClassLoader(new FilteredClassLoader(AuditApplicationEvent.class))
        .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
        .run(context ->
            assertThat(context).hasNotFailed().doesNotHaveBean(AuditingObservationHandler.class));
  }
}
