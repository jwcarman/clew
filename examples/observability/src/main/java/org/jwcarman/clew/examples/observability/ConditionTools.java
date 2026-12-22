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
package org.jwcarman.clew.examples.observability;

import io.swagger.v3.oas.annotations.media.Schema;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.Hint;
import org.jwcarman.clew.examples.observability.Trails.Trail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The station's ordinary tools. Each way a call can end is chosen by its input, so every shape of
 * span and metric is easy to produce: see the README's table of failure inputs.
 */
@Component
public class ConditionTools {

  /** The gauge that is always offline. */
  static final String BROKEN_GAUGE = "broken";

  /**
   * The app's own JSON-RPC error code for an offline gauge. JSON-RPC reserves -32768 to -32000 for
   * the protocol, and MCP and clew use codes in -32099 to -32000, so an application's code goes
   * outside that range.
   */
  static final int GAUGE_OFFLINE = 1001;

  private static final Logger LOG = LoggerFactory.getLogger(ConditionTools.class);
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int MIN_GAUGE_MILLIS = 10;
  private static final int MAX_GAUGE_MILLIS = 300;

  /**
   * A known trail succeeds. An unknown one throws {@link ClewToolException}: the call succeeds at
   * the protocol level with an {@code isError} result, which is {@code error.type=_OTHER}.
   */
  @ClewTool(description = "Reports the conditions on a trail", readOnly = Hint.TRUE)
  public String checkConditions(
      @Schema(description = "A trail id, such as heron-marsh") String trailId) {
    Trail trail = trail(trailId);
    LOG.info("Conditions checked on {}", trail.id());
    return "%s: open, trail dry".formatted(trail.name());
  }

  /**
   * Gauge {@code broken} fails with a JSON-RPC error of the app's own ({@link #GAUGE_OFFLINE}),
   * which is an error: {@code error.type=1001} and span status ERROR described by "Gauge offline".
   * Any other gauge answers after 10 to 300 ms of work, which spreads the latency panels.
   */
  @ClewTool(description = "Reads a stream gauge", readOnly = Hint.TRUE)
  public String readGauge(@Schema(description = "A gauge id, such as north-fork") String gaugeId) {
    if (BROKEN_GAUGE.equals(gaugeId)) {
      LOG.warn("Gauge {} is offline", gaugeId);
      throw new ClewProtocolException(ProtocolError.of(GAUGE_OFFLINE, "Gauge offline"));
    }
    long millis = (long) MIN_GAUGE_MILLIS + RANDOM.nextInt(MAX_GAUGE_MILLIS - MIN_GAUGE_MILLIS + 1);
    // Stands in for a slow device read.
    LockSupport.parkNanos(Duration.ofMillis(millis).toNanos());
    LOG.info("Gauge {} read in {} ms", gaugeId, millis);
    return "%s: 2.4 ft".formatted(gaugeId);
  }

  /**
   * Two journaled steps, each its own span ({@code clew.step forecast}, {@code clew.step route})
   * under the call's span.
   */
  @ClewTool(description = "Plans a route: the forecast, then the route")
  public String planRoute(
      @Schema(description = "A trail id, such as heron-marsh") String trailId,
      ClewToolContext ctx) {
    Trail trail = trail(trailId);
    String forecast = ctx.step("forecast", String.class, () -> "clear, light wind");
    String route = ctx.step("route", String.class, () -> "%d miles".formatted(trail.miles()));
    LOG.info("Route planned on {}", trail.id());
    return "%s. Forecast: %s. Route: %s.".formatted(trail.name(), forecast, route);
  }

  private static Trail trail(String id) {
    return Trails.find(id)
        .orElseThrow(
            () -> new ClewToolException("Unknown trail. Read trailhead://notices for the ids."));
  }
}
