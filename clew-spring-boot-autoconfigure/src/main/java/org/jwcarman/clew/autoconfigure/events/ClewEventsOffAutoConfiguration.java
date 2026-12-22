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

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Warns about published {@code @ClewEvent} payloads while {@code clew.events.enabled} is not true,
 * so that an event is not dropped without a word. It looks for no events of its own.
 */
@AutoConfiguration(after = ClewEventsAutoConfiguration.class)
@ConditionalOnMissingBean(ClewEventBridge.class)
public class ClewEventsOffAutoConfiguration {

  @Bean
  OffListener clewEventsOffListener() {
    return new OffListener();
  }

  /** Drops every event. */
  static final class OffListener extends ClewEventListener {
    @Override
    void onClewEvent(Object published, Class<?> type) {
      drop(type, ClewEventsAutoConfiguration.ENABLED + " is not true");
    }
  }
}
