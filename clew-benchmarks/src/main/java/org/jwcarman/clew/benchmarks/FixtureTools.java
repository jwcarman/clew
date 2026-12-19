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
package org.jwcarman.clew.benchmarks;

import org.jwcarman.clew.api.ClewTool;

/** The tools the benchmarks call: one without arguments and one that binds a nested record. */
public final class FixtureTools {

  /** The innermost level of the nested argument. */
  public record Address(String street, String city, String postalCode) {}

  /** The middle level of the nested argument. */
  public record Customer(String name, Address address) {}

  /** The nested record argument the second benchmark binds. */
  public record Order(String id, int quantity, Customer customer) {}

  /** Answers a constant, so the benchmark measures dispatch and nothing the tool does. */
  @ClewTool(description = "Answers a constant string")
  public String ping() {
    return "pong";
  }

  /** Takes a nested record, so binding and validation are on the request path. */
  @ClewTool(description = "Accepts an order and confirms it")
  public String placeOrder(Order order) {
    return order.id() + " for " + order.customer().name();
  }
}
