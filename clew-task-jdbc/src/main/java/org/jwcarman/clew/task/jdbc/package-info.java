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
 * clew server shares them and they survive a restart. Add {@code clew-task-jdbc} to the classpath,
 * configure a {@code DataSource}, and create the table with the reference script for your database,
 * {@code org/jwcarman/clew/task/jdbc/schema-<platform>.sql}, through Flyway, Liquibase, {@code
 * spring.sql.init} or by hand: clew never runs DDL. The auto-configuration then uses the store, and
 * fails startup naming the script if the table is missing.
 */
package org.jwcarman.clew.task.jdbc;
