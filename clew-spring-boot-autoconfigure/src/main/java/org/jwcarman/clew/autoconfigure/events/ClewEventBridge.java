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

import org.jwcarman.clew.engine.event.EventAppender;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Stores the events the application publishes through Spring's {@code ApplicationEventPublisher}. A
 * payload clew cannot store is refused at once: {@code publishEvent} throws. When the event is
 * written is up to the {@link EventWriter}.
 *
 * <p>The appender comes with the catalog and the application's access, predicate and source beans,
 * so it is asked for only once all singletons exist. An event published before that is dropped with
 * a warning: creating those beans early could fail the startup.
 */
final class ClewEventBridge extends ClewEventListener implements SmartInitializingSingleton {

  private final ObjectProvider<EventAppender> appenders;
  private final EventWriter writer;

  /** Null until all singletons exist. */
  private volatile EventAppender appender;

  ClewEventBridge(ObjectProvider<EventAppender> appenders, EventWriter writer) {
    this.appenders = appenders;
    this.writer = writer;
  }

  @Override
  public void afterSingletonsInstantiated() {
    appender = appenders.getObject();
  }

  @Override
  void onClewEvent(Object published, Class<?> type) {
    EventAppender ready = appender;
    if (ready == null) {
      drop(type, "the application is still creating its beans");
      return;
    }
    ready
        .toNewEvent(published)
        .ifPresentOrElse(
            event -> writer.write(ready, event), () -> drop(type, whyNotHosted(ready, type)));
  }

  private static String whyNotHosted(EventAppender appender, Class<?> type) {
    return appender.serves(type)
        ? "its ClewEventSource supplies it"
        : ("its record %s is outside the packages clew searches"
                + " (@AutoConfigurationPackage(basePackages = …) on a configuration class adds one)")
            .formatted(type.getName());
  }
}
