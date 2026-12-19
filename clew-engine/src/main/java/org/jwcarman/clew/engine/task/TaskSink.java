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
package org.jwcarman.clew.engine.task;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import tools.jackson.databind.JsonNode;

/**
 * The sink of a task's handler. Nothing reaches a client through it: a progress report becomes the
 * task's status message, other notifications are dropped, and there is no response, since the
 * outcome is settled into the task. A progress report made while the handler replays its journal is
 * dropped too: the status already moved past it, and a takeover must not set it back. It reports a
 * cancel once the task was cancelled, its lease was lost, or the node is closing.
 */
public final class TaskSink implements ResponseSink {

  private static final String PROGRESS = "notifications/progress";

  private final Consumer<String> statusMessages;
  private final BooleanSupplier cancelRequested;
  private final BooleanSupplier replaying;

  /**
   * Creates the sink.
   *
   * @param statusMessages receives each progress report as a status message
   * @param cancelRequested whether the task's execution was told to stop
   * @param replaying whether the handler is still replaying its journal
   */
  TaskSink(
      Consumer<String> statusMessages, BooleanSupplier cancelRequested, BooleanSupplier replaying) {
    this.statusMessages = Objects.requireNonNull(statusMessages, "statusMessages");
    this.cancelRequested = Objects.requireNonNull(cancelRequested, "cancelRequested");
    this.replaying = Objects.requireNonNull(replaying, "replaying");
  }

  /**
   * Turns {@code notifications/progress} into a status message: the report's message if it has one,
   * otherwise {@code <progress>/<total>}, or {@code <progress>} with no total. A report made while
   * the handler replays is dropped.
   */
  @Override
  public void notify(JsonRpcNotification n) {
    if (!PROGRESS.equals(n.method()) || n.params() == null || replaying.getAsBoolean()) {
      return;
    }
    statusMessages.accept(statusMessage(n.params()));
  }

  private static String statusMessage(JsonNode params) {
    JsonNode message = params.get("message");
    if (message != null && message.isString()) {
      return message.stringValue();
    }
    String progress = number(params.path("progress"));
    JsonNode total = params.get("total");
    return total != null && total.isNumber() ? progress + "/" + number(total) : progress;
  }

  /** A number as people write it: {@code 3} for 3.0, {@code 2.5} for 2.5. */
  private static String number(JsonNode value) {
    return BigDecimal.valueOf(value.asDouble()).stripTrailingZeros().toPlainString();
  }

  /**
   * A task has no response stream.
   *
   * @throws IllegalStateException always
   */
  @Override
  public void respond(JsonRpcResponse r) {
    throw new IllegalStateException("A task settles its outcome into the task store");
  }

  @Override
  public boolean cancelRequested() {
    return cancelRequested.getAsBoolean();
  }
}
