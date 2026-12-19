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

import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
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

/** {@code tools/list} through {@code ClewEngine.handle} with fifty tools registered. */
@State(Scope.Benchmark)
@BenchmarkMode({Mode.Throughput, Mode.AverageTime})
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(3)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
public class ToolListBenchmark {

  private static final int TOOLS = 50;

  private ClewEngine engine;
  private JsonRpcRequest list;

  /** Registers fifty tools, each with the nested-record schema, and checks the first call. */
  @Setup
  public void setUp() {
    engine =
        Fixtures.engine(
            IntStream.range(0, TOOLS)
                .mapToObj(i -> Fixtures.renamed("placeOrder", "place-order-%02d".formatted(i)))
                .toList());
    list = Fixtures.toolsList();
    Fixtures.requireResult(engine, list);
  }

  /** Lists every tool. */
  @Benchmark
  public JsonRpcResponse toolsListFiftyTools() {
    return Fixtures.call(engine, list);
  }
}
