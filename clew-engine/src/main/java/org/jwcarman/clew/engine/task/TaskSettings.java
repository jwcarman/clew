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
package org.jwcarman.clew.engine.task;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;

/**
 * How this node runs tasks ({@code clew.tasks.*}).
 *
 * @param ttl how long a task is kept after it is created ({@code ttl})
 * @param pollInterval how often a client is told to poll ({@code poll-interval})
 * @param leaseDuration how long a lease lasts without renewal ({@code lease-duration})
 * @param heartbeatInterval how often this node renews its leases ({@code heartbeat-interval}); at
 *     most half the lease duration, so that clocks may differ by the rest of it
 * @param maxJournalBytes the largest a task's journal may grow, in bytes ({@code max-journal-size})
 * @param nodeId this node's name in the leases it holds ({@code node-id}); it must be unique across
 *     the cluster, since a lease is fenced by it, and at most 255 characters
 * @param limits how many executions this node runs at once, and how often one reports progress
 */
public record TaskSettings(
    Duration ttl,
    Duration pollInterval,
    Duration leaseDuration,
    Duration heartbeatInterval,
    int maxJournalBytes,
    String nodeId,
    Limits limits) {

  /**
   * What bounds a node's work.
   *
   * @param maxRunning the most executions this node runs at once ({@code max-running}); at least 1
   * @param statusInterval the least time between an execution's progress status writes ({@code
   *     status-interval})
   * @param maxAttempts the most times a task is started ({@code max-attempts}); at least 1. Its
   *     first execution counts, and so does each start after it ran: after a crash, and after a
   *     graceful shutdown released its lease, alike. A start past the limit fails the task instead
   *     of running it. Resuming after an input round, and starting a task parked before it ever
   *     ran, count no attempt
   * @param maxActive the most active tasks, neither terminal nor expired, across the cluster
   *     ({@code max-active}); at least 1. A task tool call that would go past it is refused before
   *     its task is created. A node never passes it; calls racing on other nodes at the same
   *     instant can, by about one per node. Finished tasks do not count
   * @param maxActivePerOwner the most active tasks of one owner ({@code max-active-per-owner}); at
   *     least 1. The anonymous tasks count as one owner. It holds as {@code maxActive} does
   */
  public record Limits(
      int maxRunning,
      Duration statusInterval,
      int maxAttempts,
      int maxActive,
      int maxActivePerOwner) {

    /**
     * Returns the defaults: 256 executions at once, a status write at most every second, 5 attempts
     * per task, and 10,000 active tasks in all, 100 of them per owner.
     */
    public static Limits defaults() {
      return new Limits(256, Duration.ofSeconds(1), 5, 10_000, 100);
    }
  }

  private static final String PREFIX = "clew.tasks.";
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int NODE_ID_BYTES = 8;

  /** The longest node ID: a durable store keeps the lease owner in a column this wide. */
  private static final int MAX_NODE_ID_LENGTH = 255;

  /**
   * Checks the settings.
   *
   * @throws IllegalArgumentException if a duration is not positive, the ttl is over {@link
   *     TaskRequest#MAX_TTL}, the heartbeat is over half the lease, the journal cap is not
   *     positive, the node ID is blank or over 255 characters, the running cap is below 1, the
   *     status interval is not positive, or the attempt limit or an active-task cap is below 1
   */
  public TaskSettings {
    Objects.requireNonNull(ttl, "ttl");
    Objects.requireNonNull(pollInterval, "pollInterval");
    Objects.requireNonNull(leaseDuration, "leaseDuration");
    Objects.requireNonNull(heartbeatInterval, "heartbeatInterval");
    Objects.requireNonNull(nodeId, "nodeId");
    Objects.requireNonNull(limits, "limits");
    requirePositive("ttl", ttl);
    requirePositive("poll-interval", pollInterval);
    requirePositive("lease-duration", leaseDuration);
    requirePositive("heartbeat-interval", heartbeatInterval);
    if (ttl.compareTo(TaskRequest.MAX_TTL) > 0) {
      throw new IllegalArgumentException(PREFIX + "ttl must be at most 365 days, but was " + ttl);
    }
    if (heartbeatInterval.multipliedBy(2).compareTo(leaseDuration) > 0) {
      throw new IllegalArgumentException(
          PREFIX
              + "heartbeat-interval ("
              + heartbeatInterval
              + ") must be at most half of "
              + PREFIX
              + "lease-duration ("
              + leaseDuration
              + ")");
    }
    if (maxJournalBytes <= 0) {
      throw new IllegalArgumentException(
          PREFIX + "max-journal-size must be positive, but was " + maxJournalBytes);
    }
    if (nodeId.isBlank()) {
      throw new IllegalArgumentException(PREFIX + "node-id must not be blank");
    }
    if (nodeId.length() > MAX_NODE_ID_LENGTH) {
      throw new IllegalArgumentException(
          PREFIX
              + "node-id must be at most "
              + MAX_NODE_ID_LENGTH
              + " characters, but is "
              + nodeId.length());
    }
    requireAtLeastOne("max-running", limits.maxRunning());
    Objects.requireNonNull(limits.statusInterval(), "statusInterval");
    requirePositive("status-interval", limits.statusInterval());
    requireAtLeastOne("max-attempts", limits.maxAttempts());
    requireAtLeastOne("max-active", limits.maxActive());
    requireAtLeastOne("max-active-per-owner", limits.maxActivePerOwner());
  }

  /**
   * Returns the defaults: a one-hour ttl, a one-second poll interval, 30-second leases renewed
   * every 10 seconds, a 1 MiB journal, 256 executions at once, a status write at most every second,
   * 5 attempts per task, 10,000 active tasks of which 100 per owner, and a new random node ID on
   * each call, so no two runners share one.
   */
  public static TaskSettings defaults() {
    return new TaskSettings(
        Duration.ofHours(1),
        Duration.ofSeconds(1),
        Duration.ofSeconds(30),
        Duration.ofSeconds(10),
        1_048_576,
        randomNodeId(),
        Limits.defaults());
  }

  /** Returns the most executions this node runs at once. */
  public int maxRunning() {
    return limits.maxRunning();
  }

  /** Returns the least time between an execution's progress status writes. */
  public Duration statusInterval() {
    return limits.statusInterval();
  }

  /**
   * Returns the most times a task is started: its first execution, and each later claim of a task
   * that has run. A resume after an input round, and the claim of a task parked before it ever ran,
   * count nothing.
   */
  public int maxAttempts() {
    return limits.maxAttempts();
  }

  /** Returns the most active tasks across the cluster. */
  public int maxActive() {
    return limits.maxActive();
  }

  /** Returns the most active tasks of one owner. */
  public int maxActivePerOwner() {
    return limits.maxActivePerOwner();
  }

  /** Returns a new random node ID: 64 random bits as 16 lowercase hex characters. */
  public static String randomNodeId() {
    byte[] bytes = new byte[NODE_ID_BYTES];
    RANDOM.nextBytes(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  private static void requireAtLeastOne(String property, int value) {
    if (value < 1) {
      throw new IllegalArgumentException(
          PREFIX + property + " must be at least 1, but was " + value);
    }
  }

  private static void requirePositive(String property, Duration value) {
    if (value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException(PREFIX + property + " must be positive, but was " + value);
    }
  }
}
