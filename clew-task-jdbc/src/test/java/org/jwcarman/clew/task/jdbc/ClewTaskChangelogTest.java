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
package org.jwcarman.clew.task.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import liquibase.ChecksumVersion;
import liquibase.Scope;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.exception.LiquibaseException;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.ResourceAccessor;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Pins the identity of the shipped change sets. Liquibase records each change set's checksum and
 * refuses to start when a released one changes, so a change to a schema script (comments included),
 * to its {@code modifySql} or to the change set's id breaks every database already migrated. A
 * failure here means: add a new change set instead.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewTaskChangelogTest {

  static final String PATH = "org/jwcarman/clew/task/jdbc/clew-task.changelog.yaml";

  /** The released checksums, by change set id, with the default table name. */
  static final Map<String, String> CHECKSUMS =
      Map.of(
          "clew-task-1-postgresql", "9:557de87b41e8e49d2fea7218f04d10fa",
          "clew-task-1-mysql", "9:de11e9f7c927e65dac0d963df3631099",
          "clew-task-1-h2", "9:b21066ae95ad14307f738968f1740489",
          "clew-task-1-mariadb", "9:8930d9cd735958c21a98ac546850a1e5");

  private static final String TABLE_PARAMETER = "clew_task_table";

  /** The checksum of each change set, by id, parsed with {@code parameters}. */
  static Map<String, String> checksums(ChangeLogParameters parameters) throws LiquibaseException {
    // The scope's own class path accessor, which Liquibase owns and closes.
    ResourceAccessor accessor = Scope.getCurrentScope().getResourceAccessor();
    DatabaseChangeLog changeLog = parse(parameters, accessor);
    Map<String, String> checksums = new LinkedHashMap<>();
    for (ChangeSet changeSet : changeLog.getChangeSets()) {
      assertThat(changeSet.getAuthor()).isEqualTo("clew");
      checksums.put(
          changeSet.getId(), changeSet.generateCheckSum(ChecksumVersion.latest()).toString());
    }
    return checksums;
  }

  private static DatabaseChangeLog parse(ChangeLogParameters parameters, ResourceAccessor accessor)
      throws LiquibaseException {
    return ChangeLogParserFactory.getInstance()
        .getParser(PATH, accessor)
        .parse(PATH, parameters, accessor);
  }

  @Nested
  class Checksums {

    @Test
    void are_the_released_ones() throws LiquibaseException {
      assertThat(checksums(new ChangeLogParameters())).isEqualTo(CHECKSUMS);
    }

    @Test
    void include_the_table_name() throws LiquibaseException {
      ChangeLogParameters parameters = new ChangeLogParameters();
      parameters.set(TABLE_PARAMETER, "mcp_tasks");

      Map<String, String> renamed = checksums(parameters);

      assertThat(renamed).containsOnlyKeys(CHECKSUMS.keySet());
      CHECKSUMS.forEach((id, checksum) -> assertThat(renamed).doesNotContainEntry(id, checksum));
    }
  }
}
