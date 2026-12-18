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
package org.jwcarman.clew.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.function.Supplier;

/**
 * Makes a {@link ClewTool} method a task-capable tool: a long-running call that the client can poll
 * and that, by default, continues on another node if its node is lost (see {@link #onTakeover()}).
 * Pair it with {@code @ClewTool} on the same method; otherwise startup fails, naming the method.
 *
 * <p>A client that declares the {@code io.modelcontextprotocol/tasks} extension gets the following.
 * The tool runs synchronously until its first {@link ClewContext#step(String, Class, Supplier)
 * step}. Any elicitation before that step is answered in ordinary rounds. The first step hands the
 * call off to a task: the client receives a task to poll, and the handler resumes in the background
 * from the top, with earlier answers and step results replayed rather than asked again. A tool that
 * returns before any step gives an ordinary result and no task. A tool with no {@link ClewContext}
 * parameter cannot step, so it becomes a task before it runs.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ClewTask {

  /**
   * Whether a client must declare the tasks extension to call this tool; {@code false} by default.
   *
   * <p>When {@code true}, a client that did not declare the extension gets a "missing required
   * client capability" error (code -32021) before the handler runs. When {@code false}, such a
   * client's call runs synchronously, as an ordinary tool call with its elicitation rounds.
   */
  boolean required() default false;

  /**
   * What happens to the task when the node running it is lost; {@link TakeoverPolicy#RESUME} by
   * default.
   *
   * <p>{@link TakeoverPolicy#RESUME} replays the task from its journal on another node. {@link
   * TakeoverPolicy#FAIL} marks the task failed instead. Choose {@code FAIL} when the tool needs a
   * live credential that a replay cannot recreate, such as a fresh downstream token.
   */
  TakeoverPolicy onTakeover() default TakeoverPolicy.RESUME;
}
