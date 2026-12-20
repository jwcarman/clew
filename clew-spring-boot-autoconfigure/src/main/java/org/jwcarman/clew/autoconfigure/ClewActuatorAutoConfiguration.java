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

import org.jwcarman.clew.autoconfigure.actuate.AuditingObservationHandler;
import org.jwcarman.clew.autoconfigure.actuate.ClewInfoContributor;
import org.jwcarman.clew.autoconfigure.actuate.ClewTaskStoreHealthIndicator;
import org.jwcarman.clew.autoconfigure.oauth2.ClewOAuth2Properties;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.boot.actuate.autoconfigure.info.ConditionalOnEnabledInfoContributor;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Clew's Spring Boot Actuator support, each part only when its Actuator module is on the classpath
 * and with Boot's own switches. None needs a web server: over stdio they are read over JMX, if the
 * application exposes it.
 *
 * <ul>
 *   <li>The {@code clewTaskStore} health indicator ({@link ClewTaskStoreHealthIndicator}), with
 *       {@code spring-boot-health}; {@code management.health.clewtaskstore.enabled=false} turns it
 *       off.
 *   <li>The {@code info.clew} contributor ({@link ClewInfoContributor}), with {@code
 *       spring-boot-actuator}; {@code management.info.clew.enabled=false} turns it off.
 *   <li>Audit events ({@link AuditingObservationHandler}), on the same conditions as Boot's own
 *       {@code AuditListener}: an {@link AuditEventRepository} bean, and {@code
 *       management.auditevents.enabled} not false. So an event is published only when it will be
 *       stored. Boot adds the handler to its {@code ObservationRegistry}; without one, nothing is
 *       observed and nothing is audited.
 * </ul>
 *
 * <p>Each bean backs off to the application's own: a bean named {@code
 * clewTaskStoreHealthIndicator} or {@code clewInfoContributor}, as Boot's own indicators back off
 * by name, or an {@link AuditingObservationHandler} bean.
 */
// By name: Actuator's auto-configuration module is optional.
@AutoConfiguration(
    after = ClewEngineAutoConfiguration.class,
    afterName = "org.springframework.boot.actuate.autoconfigure.audit.AuditAutoConfiguration")
public class ClewActuatorAutoConfiguration {

  /** Only the nested configurations hold beans; Spring instantiates this class reflectively. */
  private ClewActuatorAutoConfiguration() {}

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass({HealthIndicator.class, ConditionalOnEnabledHealthIndicator.class})
  static class Health {

    @Bean
    @ConditionalOnMissingBean(name = "clewTaskStoreHealthIndicator")
    @ConditionalOnEnabledHealthIndicator("clewtaskstore")
    ClewTaskStoreHealthIndicator clewTaskStoreHealthIndicator(TaskStore store) {
      return new ClewTaskStoreHealthIndicator(store);
    }
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass({InfoContributor.class, ConditionalOnEnabledInfoContributor.class})
  static class Info {

    /**
     * The registries come from the handler services, the server's identity is the one {@code
     * server/discover} reports, and the transport and authentication are what is configured.
     */
    @Bean
    @ConditionalOnMissingBean(name = "clewInfoContributor")
    @ConditionalOnEnabledInfoContributor("clew")
    ClewInfoContributor clewInfoContributor(
        ClewHandlerScanner.HandlerServices services,
        ClewHandlerScanner.Identity identity,
        ObjectProvider<BannerTransport> transport,
        ObjectProvider<ClewOAuth2Properties> oauth2,
        TaskStore store) {
      return new ClewInfoContributor(
          new ClewInfoContributor.Registries(
              services.tools().tools(),
              services.prompts(),
              services.resources(),
              services.completions()),
          identity.serverInfo(),
          transport.getIfAvailable(() -> BannerTransport.ENGINE_ONLY).description(),
          oauth2.getIfAvailable() != null ? ClewInfoContributor.OAUTH2 : ClewInfoContributor.NONE,
          store);
    }
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(AuditApplicationEvent.class)
  @ConditionalOnBean(AuditEventRepository.class)
  @ConditionalOnBooleanProperty(name = "management.auditevents.enabled", matchIfMissing = true)
  static class Audit {

    @Bean
    @ConditionalOnMissingBean
    AuditingObservationHandler clewAuditingObservationHandler(ApplicationEventPublisher publisher) {
      return new AuditingObservationHandler(publisher);
    }
  }
}
