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
import org.jwcarman.clew.engine.ClewEngine;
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
 * {@code tools/call} over the whole request path below HTTP (see {@link Exchange}): a tool without
 * arguments, and a tool that binds a nested record. Average time only: the CI gate compares each
 * benchmark by name, smaller is better, so one mode with one unit keeps it honest.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(
    value = 3,
    jvmArgs = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
public class ToolCallBenchmark {

  private static final String ORDER =
      """
      {"order":{"id":"o-1","quantity":3,"customer":{"name":"Ada","address":
      {"street":"1 Main St","city":"Springfield","postalCode":"12345"}}}}\
      """;

  private Exchange noArguments;
  private Exchange recordArgument;
  private Exchange withSecurity;
  private Exchange withSecurityLive;
  private SpringSecurityFixtures rebuilding;
  private SpringSecurityFixtures live;

  /** Builds the engine and the requests, and checks each first call's content. */
  @Setup
  public void setUp() {
    ClewEngine engine =
        Fixtures.engine(List.of(Fixtures.tool("ping"), Fixtures.tool("placeOrder")));
    // Alone and as the same caller as its Spring Security counterparts below, so they compare.
    noArguments =
        new Exchange(
            Fixtures.engine(List.of(Fixtures.tool("ping"))),
            Fixtures.toolsCall("ping", null),
            SpringSecurityFixtures.CALLER);
    recordArgument = new Exchange(engine, Fixtures.toolsCall("place_order", ORDER));
    noArguments.requireText("pong");
    recordArgument.requireStructured("customer", "Ada");
    rebuilding = SpringSecurityFixtures.rebuilding();
    live = SpringSecurityFixtures.live();
    withSecurity = unannotated(rebuilding);
    withSecurityLive = unannotated(live);
  }

  /** Closes the application contexts the gates came from. */
  @TearDown
  public void tearDown() {
    rebuilding.close();
    live.close();
  }

  /**
   * The unannotated {@code ping}, as it is registered when Spring Security is on the classpath:
   * behind the gate that runs each call as its caller.
   */
  private static Exchange unannotated(SpringSecurityFixtures security) {
    Exchange exchange =
        new Exchange(
            Fixtures.engine(security.gated(List.of(Fixtures.tool("ping")))),
            Fixtures.toolsCall("ping", null),
            SpringSecurityFixtures.CALLER);
    exchange.requireText("pong");
    return exchange;
  }

  /** Calls a tool that returns a constant string. */
  @Benchmark
  public byte[] toolsCallNoArguments() {
    return noArguments.run();
  }

  /** Calls a tool that takes a nested record and returns a record. */
  @Benchmark
  public byte[] toolsCallRecordArgument() {
    return recordArgument.run();
  }

  /**
   * Calls the unannotated tool with Spring Security on the classpath and no authentication in the
   * holder: the call rebuilds its caller twice and swaps a security context in and out.
   */
  @Benchmark
  public byte[] toolsCallNoArgumentsWithSpringSecurity() {
    return withSecurity.run();
  }

  /**
   * As {@link #toolsCallNoArgumentsWithSpringSecurity()}, for a caller already authenticated in the
   * holder, as on a live HTTP request: the gate runs the call as that authentication.
   */
  @Benchmark
  public byte[] toolsCallNoArgumentsWithSpringSecurityLiveCaller() {
    return withSecurityLive.run();
  }
}
