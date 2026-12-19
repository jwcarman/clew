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

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.actuate.AuditingObservationHandler;
import org.jwcarman.clew.autoconfigure.actuate.ClewInfoContributor;
import org.jwcarman.clew.autoconfigure.actuate.ClewTaskStoreHealthIndicator;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.boot.actuate.autoconfigure.audit.AuditAutoConfiguration;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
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
    void boots_auditevents_property_turns_it_off() {
      runner
          .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
          .withPropertyValues("management.auditevents.enabled=false")
          .run(context -> assertThat(context).doesNotHaveBean(AuditingObservationHandler.class));
    }
  }

  @Nested
  class Health_and_info {

    @Test
    void health_and_info_are_registered_by_default() {
      runner.run(context -> {
        assertThat(context)
            .hasSingleBean(ClewTaskStoreHealthIndicator.class)
            .hasSingleBean(ClewInfoContributor.class);
        // Boot names the contributor after the bean, without "HealthIndicator": clewTaskStore.
        assertThat(context.getBeanNamesForType(ClewTaskStoreHealthIndicator.class))
            .containsExactly("clewTaskStoreHealthIndicator");
      });
    }

    @Test
    void boots_health_and_info_switches_are_honoured() {
      runner
          .withPropertyValues(
              "management.health.clewtaskstore.enabled=false", "management.info.clew.enabled=false")
          .run(context ->
              assertThat(context)
                  .hasNotFailed()
                  .doesNotHaveBean(ClewTaskStoreHealthIndicator.class)
                  .doesNotHaveBean(ClewInfoContributor.class));
    }

    @Test
    void boots_defaults_switches_are_honoured() {
      runner
          .withPropertyValues(
              "management.health.defaults.enabled=false", "management.info.defaults.enabled=false")
          .run(context ->
              assertThat(context)
                  .doesNotHaveBean(ClewTaskStoreHealthIndicator.class)
                  .doesNotHaveBean(ClewInfoContributor.class));
    }

    @Test
    void health_and_info_register_without_a_web_server() {
      // A plain, non-web context, as an application serving stdio has.
      new ApplicationContextRunner()
          .withPropertyValues("clew.tasks.store=memory", "spring.main.web-application-type=none")
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewActuatorAutoConfiguration.class))
          .run(context ->
              assertThat(context)
                  .hasSingleBean(ClewTaskStoreHealthIndicator.class)
                  .hasSingleBean(ClewInfoContributor.class));
    }
  }

  @Nested
  class Application_beans {

    @Test
    void an_application_health_indicator_replaces_clews() {
      HealthIndicator own = () -> Health.up().withDetail("own", true).build();
      runner
          .withBean("clewTaskStoreHealthIndicator", HealthIndicator.class, () -> own)
          .run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(ClewTaskStoreHealthIndicator.class);
            assertThat(context.getBean("clewTaskStoreHealthIndicator")).isSameAs(own);
          });
    }

    @Test
    void an_application_info_contributor_replaces_clews() {
      InfoContributor own = builder -> builder.withDetail("own", true);
      runner
          .withBean("clewInfoContributor", InfoContributor.class, () -> own)
          .run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(ClewInfoContributor.class);
            assertThat(context.getBean("clewInfoContributor")).isSameAs(own);
          });
    }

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
        .withClassLoader(
            new FilteredClassLoader(
                AuditApplicationEvent.class, HealthIndicator.class, InfoContributor.class))
        .withBean(AuditEventRepository.class, InMemoryAuditEventRepository::new)
        .run(context ->
            assertThat(context)
                .hasNotFailed()
                .doesNotHaveBean(ClewTaskStoreHealthIndicator.class)
                .doesNotHaveBean(ClewInfoContributor.class)
                .doesNotHaveBean(AuditingObservationHandler.class));
  }
}
