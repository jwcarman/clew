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

package org.jwcarman.clew.multinode;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the test tools did, shared by every node in the JVM: how often each node ran each step, and
 * the gates that hold a step until the test opens them.
 */
public final class Probe {

  private static final ConcurrentMap<String, AtomicInteger> RUNS = new ConcurrentHashMap<>();
  private static final ConcurrentMap<String, Gate> GATES = new ConcurrentHashMap<>();
  private static final ConcurrentMap<String, String> OWNERS = new ConcurrentHashMap<>();

  /** The gate, one per node, at which a {@link StallingTaskStore} holds journal writes. */
  public static final String JOURNAL = "journal";

  /** The step a {@link StallingTaskStore} counts a refused journal write as. */
  public static final String REFUSED_JOURNAL = "refused-journal";

  private Probe() {}

  /**
   * Forgets every run and closes every gate, after letting through whatever an earlier test left
   * waiting at one.
   */
  public static void reset() {
    GATES.values().forEach(Gate::open);
    RUNS.clear();
    GATES.clear();
    OWNERS.clear();
  }

  /**
   * The name the run of {@code step} on {@code node} saw as its caller, or null if it never ran.
   */
  public static String owner(String node, String step) {
    return OWNERS.get(key(node, step));
  }

  /** Records the name a run of {@code step} on {@code node} saw as its caller. */
  static void sawOwner(String node, String step, String name) {
    OWNERS.put(key(node, step), name);
  }

  /** How many times {@code node} ran {@code step}. */
  public static int runs(String node, String step) {
    AtomicInteger runs = RUNS.get(key(node, step));
    return runs == null ? 0 : runs.get();
  }

  /** How many times any node ran {@code step}. */
  public static int runs(String step) {
    String suffix = "/" + step;
    return RUNS.entrySet().stream()
        .filter(entry -> entry.getKey().endsWith(suffix))
        .mapToInt(entry -> entry.getValue().get())
        .sum();
  }

  /** The gate of {@code step}, closed until {@link Gate#open()}. */
  public static Gate gate(String step) {
    return GATES.computeIfAbsent(step, _ -> new Gate());
  }

  /** The gate of {@code step} on {@code node} alone, closed until {@link Gate#open()}. */
  public static Gate gate(String node, String step) {
    return GATES.computeIfAbsent(key(node, step), _ -> new Gate());
  }

  /** Counts a run of {@code step} on {@code node} and returns the step's name as its result. */
  static String ran(String node, String step) {
    RUNS.computeIfAbsent(key(node, step), _ -> new AtomicInteger()).incrementAndGet();
    return step;
  }

  /**
   * Counts a run of {@code step} on {@code node}, then waits at the step's gate until the test
   * opens it.
   *
   * @throws IllegalStateException if the thread is interrupted while it waits
   */
  static String ranThroughGate(String node, String step) {
    ran(node, step);
    pass(gate(step), step);
    return step;
  }

  /**
   * Counts a run of {@code step} on {@code node}, then waits at the node's own gate of the step
   * until the test opens it, and returns the node's name as the step's result.
   *
   * @throws IllegalStateException if the thread is interrupted while it waits
   */
  static String ranThroughOwnGate(String node, String step) {
    ran(node, step);
    pass(gate(node, step), step);
    return node;
  }

  /**
   * Holds a journal write on {@code node} at the node's {@value #JOURNAL} gate, telling the test it
   * arrived, until the test opens the gate. An interrupt, as the closing node stops the execution,
   * lets the write go on with the thread still interrupted.
   */
  static void stallJournal(String node) {
    Gate gate = gate(node, JOURNAL);
    gate.entered.countDown();
    try {
      gate.open.await();
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  private static void pass(Gate gate, String step) {
    gate.entered.countDown();
    try {
      gate.open.await();
    } catch (InterruptedException e) {
      gate.interrupted.countDown();
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted at the gate of step " + step, e);
    }
  }

  private static String key(String node, String step) {
    return node + "/" + step;
  }

  /** Holds a step until the test opens it, and tells the test when a step reached it. */
  public static final class Gate {

    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch open = new CountDownLatch(1);
    private final CountDownLatch interrupted = new CountDownLatch(1);

    private Gate() {}

    /** Lets every waiting and later run of the step through. */
    public void open() {
      open.countDown();
    }

    /** Waits up to {@code timeout} for a run of the step to reach the gate. */
    public boolean awaitEntered(Duration timeout) {
      return await(entered, timeout);
    }

    /** Waits up to {@code timeout} for a run waiting at the gate to be interrupted. */
    public boolean awaitInterrupted(Duration timeout) {
      return await(interrupted, timeout);
    }

    private static boolean await(CountDownLatch latch, Duration timeout) {
      try {
        return latch.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while waiting at a gate", e);
      }
    }
  }
}
