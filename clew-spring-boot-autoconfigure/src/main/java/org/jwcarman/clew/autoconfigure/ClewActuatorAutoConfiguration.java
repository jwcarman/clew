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
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;

/**
 * Clew's audit events ({@link AuditingObservationHandler}), on the same conditions as Boot's own
 * {@code AuditListener}: Actuator on the classpath, an {@link AuditEventRepository} bean, and
 * {@code management.auditevents.enabled} not false. So an event is published only when it will be
 * stored. Boot adds the handler to its {@code ObservationRegistry}; without one, nothing is
 * observed and nothing is audited. It needs no web server.
 *
 * <p>The handler backs off to the application's own {@link AuditingObservationHandler} bean.
 */
// By name: Actuator's auto-configuration module is optional.
@AutoConfiguration(
    after = ClewEngineAutoConfiguration.class,
    afterName = "org.springframework.boot.actuate.autoconfigure.audit.AuditAutoConfiguration")
@ConditionalOnClass(AuditApplicationEvent.class)
@ConditionalOnBean(AuditEventRepository.class)
@ConditionalOnBooleanProperty(name = "management.auditevents.enabled", matchIfMissing = true)
public class ClewActuatorAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean
  AuditingObservationHandler clewAuditingObservationHandler(ApplicationEventPublisher publisher) {
    return new AuditingObservationHandler(publisher);
  }
}
