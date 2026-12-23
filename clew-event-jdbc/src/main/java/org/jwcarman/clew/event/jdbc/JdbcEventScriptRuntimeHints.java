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
package org.jwcarman.clew.event.jdbc;

import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * This module's reference scripts, as resources of a native image. An application that applies one
 * with {@code spring.sql.init} names it by a classpath location Spring Boot's own hints do not
 * cover, so without this the image starts and fails to find the script. Registered through this
 * module's {@code META-INF/spring/aot.factories}.
 */
final class JdbcEventScriptRuntimeHints implements RuntimeHintsRegistrar {

  /** The scripts, one per platform: {@code schema-postgresql.sql} and so on. */
  static final String SCRIPTS = "org/jwcarman/clew/event/jdbc/schema-*.sql";

  @Override
  public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    hints.resources().registerPattern(SCRIPTS);
  }
}
