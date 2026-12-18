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
/**
 * A JDBC-backed {@code TaskStore}: tasks live in a relational database table, so every node of a
 * clew server shares them and they survive a restart. Add {@code clew-task-jdbc} to the classpath
 * and configure a {@code DataSource}: migratory creates the table at startup by running the
 * Liquibase changelog {@code org/jwcarman/clew/task/jdbc/clew-task.changelog.yaml}, and the
 * auto-configuration uses the store. Without Liquibase, apply the schema for your database from
 * {@code org/jwcarman/clew/task/jdbc/schema-<platform>.sql}.
 */
package org.jwcarman.clew.task.jdbc;
