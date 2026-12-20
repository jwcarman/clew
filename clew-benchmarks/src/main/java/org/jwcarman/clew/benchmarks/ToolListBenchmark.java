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

import java.util.Arrays;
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

/**
 * {@code tools/list} over the whole request path below HTTP: fifty tools, fifty guarded tools with
 * their open twins, and two hundred tools behind the costliest gates.
 */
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

  private static final int MANY_TOOLS = 200;

  private Exchange list;
  private Exchange simple;
  private Exchange simpleHalf;
  private Exchange guarded;
  private Exchange guardedLive;
  private Exchange guardedMany;
  private SpringSecurityFixtures rebuilding;
  private SpringSecurityFixtures live;

  /**
   * Registers each fixture's tools and checks each lists what it should. The guarded fixtures and
   * their open twins share their tool descriptors, and the twin of the fifty guarded tools must
   * answer the same bytes, so the difference between them is the gates and their per-request
   * security setup.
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

    List<RegisteredTool> fifty = guardedTools();
    List<RegisteredTool> granted =
        IntStream.range(0, TOOLS).filter(i -> i % 2 == 0).mapToObj(fifty::get).toList();
    simple = openList(fifty);
    simpleHalf = openList(granted);
    rebuilding = SpringSecurityFixtures.rebuilding();
    live = SpringSecurityFixtures.live();
    guarded = guardedList(rebuilding, fifty, granted.size());
    guardedLive = guardedList(live, fifty, granted.size());
    if (!Arrays.equals(guarded.run(), simpleHalf.run())) {
      throw new IllegalStateException("The guarded list and its open twin answer differently");
    }
    guardedMany = guardedList(rebuilding, policyTools(), MANY_TOOLS);
  }

  /**
   * Fifty tools, each behind a {@code @PreAuthorize} on an authority: the even ones on {@code
   * SCOPE_read}, which the caller holds, and the odd ones on {@code SCOPE_write}, which it lacks.
   * Ungated here; {@link #guardedList} puts them behind their gates.
   */
  private static List<RegisteredTool> guardedTools() {
    return IntStream.range(0, TOOLS)
        .mapToObj(i ->
            Fixtures.renamed(
                i % 2 == 0 ? "guardedRead" : "guardedWrite", "guarded-%02d".formatted(i)))
        .toList();
  }

  /**
   * Two hundred tools behind the costliest gates the smoke app has: {@code hasAuthority} and an
   * {@code @bean} reference, and on every fourth also a JSR-250 role. The caller passes them all.
   */
  private static List<RegisteredTool> policyTools() {
    return IntStream.range(0, MANY_TOOLS)
        .mapToObj(i ->
            Fixtures.renamed(
                i % 4 == 3 ? "policyReadAsAgent" : "policyRead", "policy-%03d".formatted(i)))
        .toList();
  }

  /** {@code tools}, with no gate and no Spring Security. */
  private static Exchange openList(List<RegisteredTool> tools) {
    Exchange exchange = new Exchange(Fixtures.engine(tools), Fixtures.toolsList());
    exchange.requireTools(tools.size());
    return exchange;
  }

  /**
   * {@code tools}, each behind its gate from {@code security}, listed for the guarded caller;
   * checks that it is listed exactly {@code listed} of them.
   */
  private static Exchange guardedList(
      SpringSecurityFixtures security, List<RegisteredTool> tools, int listed) {
    Exchange exchange =
        new Exchange(
            Fixtures.engine(security.gated(tools)),
            Fixtures.toolsList(),
            SpringSecurityFixtures.CALLER);
    exchange.requireTools(listed);
    return exchange;
  }

  /** Closes the application contexts the guarded gates came from. */
  @TearDown
  public void tearDown() {
    rebuilding.close();
    live.close();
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
   * Lists the two hundred tools behind the costliest gates, every one granted, for a caller with no
   * authentication in the holder: the upper bound that decides whether guarded lists need a cache.
   */
  @Benchmark
  public byte[] toolsListTwoHundredGuardedTools() {
    return guardedMany.run();
  }

  /**
   * Lists the fifty guarded tools' descriptors with no gate and no Spring Security: what the
   * guarded benchmark would cost if every tool were listed.
   */
  @Benchmark
  public byte[] toolsListFiftySimpleOpenTools() {
    return simple.run();
  }

  /**
   * Lists the twenty-five tools the guarded benchmark grants, with no gate: the open twin of {@link
   * #toolsListFiftyGuardedTools()}, whose response is the same bytes, so their difference is the
   * cost of the gates.
   */
  @Benchmark
  public byte[] toolsListTwentyFiveSimpleOpenTools() {
    return simpleHalf.run();
  }
}
