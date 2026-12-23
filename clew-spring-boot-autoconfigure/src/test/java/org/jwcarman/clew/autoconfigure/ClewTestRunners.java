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

import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

/**
 * Context runners for tests that are not about store selection. With a durable store module on the
 * classpath, the engine refuses to fall back to memory unless it is asked to, so these runners ask.
 */
public final class ClewTestRunners {

  private static final String[] MEMORY_STORES = {
    "clew.tasks.store=memory", "clew.events.store=memory"
  };

  private ClewTestRunners() {}

  /** Returns a runner that keeps tasks and events in memory. */
  public static ApplicationContextRunner applicationContext() {
    return new ApplicationContextRunner().withPropertyValues(MEMORY_STORES);
  }

  /** Returns a web runner that keeps tasks and events in memory. */
  public static WebApplicationContextRunner webApplicationContext() {
    return new WebApplicationContextRunner().withPropertyValues(MEMORY_STORES);
  }
}
