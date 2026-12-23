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

import java.util.List;

/**
 * The {@code @ClewEvent} types found at build time. The code Spring's AOT processing generates
 * registers it, since a native image has no class files to scan.
 *
 * @param classNames the types' names
 */
public record RecordedEvents(List<String> classNames) {

  /** The name it is registered under. */
  public static final String BEAN_NAME = "clewRecordedEvents";
}
