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

import java.util.regex.Pattern;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The JDBC event store's configuration properties, bound from {@code clew.events.jdbc.}. They are
 * not part of {@link ClewProperties} so that the store's settings stay out of {@link
 * ClewProperties.Events}.
 *
 * @param tablePrefix what the names of the two tables start with, as {@code prefix} or {@code
 *     schema.prefix}; {@code clew_} by default, for {@code clew_event} and {@code
 *     clew_event_counter}. It is put into the store's SQL as it is, so it must be a plain
 *     identifier.
 */
@ConfigurationProperties("clew.events.jdbc")
public record ClewJdbcEventStoreProperties(@DefaultValue("clew_") String tablePrefix) {

  /** A plain identifier, optionally qualified by a schema; the store checks the same. */
  private static final Pattern PREFIX = Pattern.compile("[A-Za-z_]\\w*(\\.[A-Za-z_]\\w*)?");

  /** Checks that the prefix is safe to put into SQL. */
  public ClewJdbcEventStoreProperties {
    if (tablePrefix == null || !PREFIX.matcher(tablePrefix).matches()) {
      throw new IllegalArgumentException(
          "clew.events.jdbc.table-prefix must be an identifier, optionally schema-qualified, but is"
              + " '"
              + tablePrefix
              + "'");
    }
  }
}
