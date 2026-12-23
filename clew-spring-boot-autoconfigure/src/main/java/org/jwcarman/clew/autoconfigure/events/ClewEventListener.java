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

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;

/**
 * Picks the {@code @ClewEvent} payloads out of what the application publishes. It sees every
 * payload any part of the application publishes, so for another type it only looks for the
 * annotation.
 */
abstract class ClewEventListener implements ApplicationListener<PayloadApplicationEvent<?>> {

  private static final Logger LOG = LoggerFactory.getLogger(ClewEventListener.class);

  private final Set<String> warned = ConcurrentHashMap.newKeySet();

  /**
   * Handles a published event.
   *
   * @param published the payload, or a {@link ClewEventOccurrence} of one
   * @param type the payload's class, which has {@code @ClewEvent}
   */
  abstract void onClewEvent(Object published, Class<?> type);

  @Override
  public final void onApplicationEvent(PayloadApplicationEvent<?> event) {
    Object published = event.getPayload();
    Object payload =
        published instanceof ClewEventOccurrence<?> occurrence ? occurrence.data() : published;
    Class<?> type = payload.getClass();
    if (type.isAnnotationPresent(ClewEvent.class)) {
      onClewEvent(published, type);
    }
  }

  /** False: the transaction an event belongs to is on the publisher's thread. */
  @Override
  public final boolean supportsAsyncExecution() {
    return false;
  }

  /** Says once for each type and reason that its events are not stored. */
  final void drop(Class<?> type, String reason) {
    String message =
        "Event '%s' is published but %s; clew drops it"
            .formatted(type.getAnnotation(ClewEvent.class).name(), reason);
    if (warned.add(message)) {
      LOG.warn(message);
    }
  }
}
