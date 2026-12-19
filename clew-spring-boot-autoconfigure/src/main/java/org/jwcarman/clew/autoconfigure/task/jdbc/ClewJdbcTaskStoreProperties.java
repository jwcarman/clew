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
package org.jwcarman.clew.autoconfigure.task.jdbc;

import java.util.regex.Pattern;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The JDBC task store's configuration properties, bound from {@code clew.tasks.jdbc.}. They are not
 * part of {@link ClewProperties} so that the store's settings stay out of {@link
 * ClewProperties.Tasks}.
 *
 * @param tableName the table that holds the tasks, as {@code name} or {@code schema.name}; {@code
 *     clew_task} by default. It is put into the store's SQL as it is, so it must be a plain
 *     identifier.
 */
@ConfigurationProperties("clew.tasks.jdbc")
public record ClewJdbcTaskStoreProperties(@DefaultValue("clew_task") String tableName) {

  /** A plain identifier, optionally qualified by a schema; the store checks the same. */
  private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z_]\\w*(\\.[A-Za-z_]\\w*)?");

  /** Checks that the table name is safe to put into SQL. */
  public ClewJdbcTaskStoreProperties {
    if (tableName == null || !TABLE_NAME.matcher(tableName).matches()) {
      throw new IllegalArgumentException(
          "clew.tasks.jdbc.table-name must be an identifier, optionally schema-qualified, but is '"
              + tableName
              + "'");
    }
  }
}
