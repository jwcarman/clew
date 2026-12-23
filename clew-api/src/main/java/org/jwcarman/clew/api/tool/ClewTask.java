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
package org.jwcarman.clew.api.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;

/**
 * Makes a {@link ClewTool} method a task-capable tool: a long-running call that the client can poll
 * and that, by default, continues on another node if its node is lost (see {@link #onTakeover()}).
 * Pair it with {@code @ClewTool} on the same method; otherwise startup fails, naming the method.
 *
 * <p>A client that declares the {@code io.modelcontextprotocol/tasks} extension gets the following.
 * The tool runs synchronously until its first {@link ClewToolContext#step(String, Class, Supplier)
 * step}. Any elicitation before that step is answered in ordinary rounds. The first step hands the
 * call off to a task: the client receives a task to poll, and the handler resumes in the background
 * from the top, with earlier answers and step results replayed rather than asked again. A tool that
 * returns before any step gives an ordinary result and no task. A tool with no {@link
 * ClewToolContext} parameter cannot step, so it becomes a task before it runs.
 *
 * <p>After the handoff the task runs on a background virtual thread with no request context: no
 * request attributes and no MDC, on every node, the node that created the task included. With
 * Spring Security, its {@code SecurityContext} holds an {@code Authentication} rebuilt from the
 * creator's identity, not the request's own, so {@code @PreAuthorize} works in a task. The handler
 * starts again from the top there, so even its code before the first step runs without that
 * context. The task's owner, the creator's {@link ClewIdentity#key()}, decides who may poll, update
 * and cancel it. The handler sees the creator's identity through {@link
 * ClewToolContext#identity()}, issuer, subject and claims, as a snapshot taken when the task was
 * created and never refreshed. No access token is stored, so a tool that needs the caller's
 * credentials is not a task tool. Tool arguments come from the client, so they are never proof of
 * identity, and they are stored with the task until its ttl.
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
   * TakeoverPolicy#FAIL} marks the task failed instead. Choose {@code FAIL} when the tool's work
   * must not be replayed after the node running it is lost.
   */
  TakeoverPolicy onTakeover() default TakeoverPolicy.RESUME;
}
