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

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.security.RolesAllowed;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * The tools the benchmarks call: one without arguments, and one that binds a nested record and
 * returns a record, so its listing carries an output schema, a hint and an icon as a real tool's
 * would. Not final: the guarded benchmarks call them through Spring's method-security proxy.
 */
public class FixtureTools {

  /** The innermost level of the nested argument. */
  public record Address(
      @Schema(description = "The street") String street,
      @Schema(description = "The city") String city,
      @Schema(description = "The postal code") String postalCode) {}

  /** The middle level of the nested argument. */
  public record Customer(
      @Schema(description = "The name") String name,
      @Schema(description = "The address") Address address) {}

  /** The nested record argument the second benchmark binds. */
  public record Order(
      @Schema(description = "The id") String id,
      @Schema(description = "The quantity") int quantity,
      @Schema(description = "The customer") Customer customer) {}

  /** Answers a constant, so the benchmark measures dispatch and nothing the tool does. */
  @ClewTool(description = "Answers a constant string")
  public String ping() {
    return "pong";
  }

  /** The structured result of placing an order. */
  public record Confirmation(String orderId, String customer, int quantity) {}

  /**
   * Takes a nested record and returns a record, so binding, validation and structured results are
   * on the request path.
   */
  @ClewTool(description = "Accepts an order and confirms it", destructive = Hint.FALSE)
  @ClewIcon(src = "https://example.com/order.png", mimeType = "image/png", sizes = "48x48")
  public Confirmation placeOrder(@Schema(description = "The order") Order order) {
    return new Confirmation(order.id(), order.customer().name(), order.quantity());
  }

  /** A tool guarded by the authority the guarded benchmarks' caller holds. */
  @ClewTool(description = "Answers a constant to a caller with the read scope")
  @PreAuthorize("hasAuthority('SCOPE_read')")
  public String guardedRead() {
    return "pong";
  }

  /**
   * A tool behind the costliest gate the smoke app has: an authority and an {@code @bean}
   * reference, which the guarded benchmarks' caller passes.
   */
  @ClewTool(description = "Answers a constant to a caller with the read scope the policy admits")
  @PreAuthorize("hasAuthority('SCOPE_read') and @policy.open()")
  public String policyRead() {
    return "pong";
  }

  /** As {@link #policyRead()}, and behind a JSR-250 role the guarded benchmarks' caller holds. */
  @ClewTool(description = "Answers a constant to an agent with the read scope the policy admits")
  @PreAuthorize("hasAuthority('SCOPE_read') and @policy.open()")
  @RolesAllowed("agent")
  public String policyReadAsAgent() {
    return "pong";
  }

  /** A tool guarded by an authority the guarded benchmarks' caller lacks. */
  @ClewTool(description = "Answers a constant to a caller with the write scope")
  @PreAuthorize("hasAuthority('SCOPE_write')")
  public String guardedWrite() {
    return "pong";
  }
}
