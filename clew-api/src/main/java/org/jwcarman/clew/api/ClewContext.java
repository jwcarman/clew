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

/**
 * The running request, as a handler sees it: declare a parameter of this type on any handler method
 * and clew passes it in. It is never an argument and never appears in a schema. Declare it plainly:
 * a {@code ClewContext} parameter with {@code @ClewParam}, or one wrapped in another type (such as
 * {@code Optional<ClewContext>}), fails startup.
 *
 * <pre>{@code
 * @ClewTool
 * public String importAll(ClewContext ctx) {
 *   ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"));
 *   ...
 * }
 * }</pre>
 *
 * <p>Clew implements this interface; do not implement it yourself, since later versions add methods
 * to it. Use it only on the thread that called the handler.
 */
public interface ClewContext {

  /**
   * Reports progress to the client, if the request asked for it with a {@code progressToken};
   * otherwise does nothing. A value not greater than the last one reported is dropped with a
   * warning, since progress must increase, and a report after the request was cancelled is dropped.
   *
   * @throws IllegalStateException if called from any thread other than the handler's own, or, with
   *     a {@code progressToken}, after the request has ended
   */
  void progress(Progress progress);

  /**
   * Returns whether this request was cancelled: the client's cancel reached it, or the handler's
   * thread is interrupted (as on a disconnect or timeout). A cancel stays visible even if the
   * handler caught the {@code InterruptedException} without restoring the interrupt. A long-running
   * handler should stop.
   */
  boolean isCancelled();
}
