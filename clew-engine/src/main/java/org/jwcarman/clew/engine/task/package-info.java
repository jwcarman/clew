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
 * The task store SPI: {@link org.jwcarman.clew.engine.task.TaskStore} and the {@link
 * org.jwcarman.clew.engine.task.TaskRecord} it holds, with an in-memory implementation.
 *
 * <p>The store, the record and its parts are public API that other stores implement against.
 *
 * <p>{@link org.jwcarman.clew.engine.task.TaskRunner}, {@link
 * org.jwcarman.clew.engine.task.TaskSettings}, {@link org.jwcarman.clew.engine.task.TaskWork},
 * {@link org.jwcarman.clew.engine.task.TaskSink} and {@link
 * org.jwcarman.clew.engine.task.TaskIdentity} run tasks on a node. They are
 * <strong>Internal</strong>: not part of clew's API, and they may change in any minor version,
 * without notice.
 */
package org.jwcarman.clew.engine.task;
