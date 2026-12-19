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

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/** {@code tools/list} over the whole request path below HTTP with fifty tools registered. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(
    value = 3,
    jvmArgs = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
public class ToolListBenchmark {

  private static final int TOOLS = 50;

  private Exchange list;
  private Exchange simple;
  private Exchange simpleHalf;
  private Exchange guarded;
  private Exchange guardedLive;
  private SpringSecurityFixtures rebuilding;
  private SpringSecurityFixtures live;

  /**
   * Registers fifty tools, each with the nested-record input and output schemas, a hint and an
   * icon, and checks all fifty are listed.
   */
  @Setup
  public void setUp() {
    ClewEngine engine =
        Fixtures.engine(
            IntStream.range(0, TOOLS)
                .mapToObj(i -> Fixtures.renamed("placeOrder", "place-order-%02d".formatted(i)))
                .toList());
    list = new Exchange(engine, Fixtures.toolsList());
    list.requireTools(TOOLS);
    simple = simpleList(TOOLS);
    simpleHalf = simpleList(TOOLS / 2);
    rebuilding = SpringSecurityFixtures.rebuilding();
    live = SpringSecurityFixtures.live();
    guarded = guardedList(rebuilding);
    guardedLive = guardedList(live);
  }

  /**
   * Fifty (or twenty-five) of the guarded fixtures' shape, with no gate: the baseline that lists
   * the same tools the guarded benchmark lists, without Spring Security.
   */
  private static Exchange simpleList(int count) {
    Exchange exchange = new Exchange(Fixtures.engine(simpleTools(count)), Fixtures.toolsList());
    exchange.requireTools(count);
    return exchange;
  }

  private static List<RegisteredTool> simpleTools(int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> Fixtures.renamed("guardedRead", "guarded-%02d".formatted(i)))
        .toList();
  }

  /** Closes the application contexts the guarded gates came from. */
  @TearDown
  public void tearDown() {
    rebuilding.close();
    live.close();
  }

  /**
   * Fifty tools, each behind a {@code @PreAuthorize} on an authority: twenty-five on {@code
   * SCOPE_read}, which the caller holds, and twenty-five on {@code SCOPE_write}, which it lacks.
   * Checks that the caller is listed exactly the first twenty-five.
   */
  private static Exchange guardedList(SpringSecurityFixtures security) {
    List<RegisteredTool> tools =
        IntStream.range(0, TOOLS)
            .mapToObj(i ->
                Fixtures.renamed(
                    i % 2 == 0 ? "guardedRead" : "guardedWrite", "guarded-%02d".formatted(i)))
            .toList();
    Exchange exchange =
        new Exchange(
            Fixtures.engine(security.gated(tools)),
            Fixtures.toolsList(),
            SpringSecurityFixtures.CALLER);
    exchange.requireTools(TOOLS / 2);
    return exchange;
  }

  /** Lists every tool and encodes the listing, so its size counts. */
  @Benchmark
  public byte[] toolsListFiftyTools() {
    return list.run();
  }

  /**
   * Lists the fifty guarded tools, half of them granted, for a caller with no authentication in the
   * holder: each gate rebuilds it, which is what a transport with no principal costs.
   */
  @Benchmark
  public byte[] toolsListFiftyGuardedTools() {
    return guarded.run();
  }

  /**
   * As {@link #toolsListFiftyGuardedTools()}, for a caller already authenticated in the holder, as
   * on a live HTTP request behind Spring Security's filter chain.
   */
  @Benchmark
  public byte[] toolsListFiftyGuardedToolsLiveCaller() {
    return guardedLive.run();
  }

  /**
   * Lists fifty tools of the guarded fixtures' shape with no gate and no Spring Security: what the
   * guarded benchmark would cost if every tool were listed.
   */
  @Benchmark
  public byte[] toolsListFiftySimpleOpenTools() {
    return simple.run();
  }

  /**
   * Lists twenty-five tools of the guarded fixtures' shape with no gate: the same response as the
   * guarded benchmark's, so their difference is the cost of the gates.
   */
  @Benchmark
  public byte[] toolsListTwentyFiveSimpleOpenTools() {
    return simpleHalf.run();
  }
}
