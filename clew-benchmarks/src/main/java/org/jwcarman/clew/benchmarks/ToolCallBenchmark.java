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
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * {@code tools/call} through {@code ClewEngine.handle}: a tool without arguments, and a tool that
 * binds a nested record.
 */
@State(Scope.Benchmark)
@BenchmarkMode({Mode.Throughput, Mode.AverageTime})
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(3)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
public class ToolCallBenchmark {

  private static final String ORDER =
      """
      {"order":{"id":"o-1","quantity":3,"customer":{"name":"Ada","address":
      {"street":"1 Main St","city":"Springfield","postalCode":"12345"}}}}\
      """;

  private ClewEngine engine;
  private JsonRpcRequest noArguments;
  private JsonRpcRequest recordArgument;

  /** Builds the engine and the requests, and checks that each first call returns a result. */
  @Setup
  public void setUp() {
    engine = Fixtures.engine(List.of(Fixtures.tool("ping"), Fixtures.tool("placeOrder")));
    noArguments = Fixtures.toolsCall("ping", null);
    recordArgument = Fixtures.toolsCall("place-order", Fixtures.json().readTree(ORDER));
    Fixtures.requireResult(engine, noArguments);
    Fixtures.requireResult(engine, recordArgument);
  }

  /** Calls a tool that returns a constant string. */
  @Benchmark
  public JsonRpcResponse toolsCallNoArguments() {
    return Fixtures.call(engine, noArguments);
  }

  /** Calls a tool that takes a nested record. */
  @Benchmark
  public JsonRpcResponse toolsCallRecordArgument() {
    return Fixtures.call(engine, recordArgument);
  }
}
