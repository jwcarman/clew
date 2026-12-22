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

package org.jwcarman.clew.examples.events;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jwcarman.clew.api.tool.ClewTool;
import org.springframework.stereotype.Component;

/**
 * Stands in for whatever ships orders in a real application. Any signed-in user may call it, for
 * any customer: a real tool needs a rule of its own.
 */
@Component
public class OrderTools {

  private final OrderOutbox outbox;

  OrderTools(OrderOutbox outbox) {
    this.outbox = outbox;
  }

  @ClewTool(description = "Ships an order")
  public String shipOrder(
      @Schema(description = "The order's id, such as A-1") String orderId,
      @Schema(description = "The customer it belongs to") String customerId) {
    outbox.add(orderId, customerId);
    return "Shipped " + orderId;
  }
}
