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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * A scheduler that runs nothing by itself: it keeps each periodic job, and {@link #beat()} runs
 * them once, on the calling thread.
 */
final class ManualHeartbeat extends AbstractExecutorService implements ScheduledExecutorService {

  private final List<Job> jobs = new ArrayList<>();

  /** Runs every periodic job that has not been cancelled, once. */
  void beat() {
    for (Job job : List.copyOf(jobs)) {
      if (!job.isCancelled()) {
        job.command.run();
      }
    }
  }

  /** The periods of the jobs scheduled so far, in nanoseconds. */
  List<Long> periodsNanos() {
    return jobs.stream().map(job -> job.periodNanos).toList();
  }

  /** Whether every job scheduled so far has been cancelled. */
  boolean allCancelled() {
    return jobs.stream().allMatch(Job::isCancelled);
  }

  @Override
  public ScheduledFuture<?> scheduleAtFixedRate(
      Runnable command, long initialDelay, long period, TimeUnit unit) {
    return periodic(command, period, unit);
  }

  @Override
  public ScheduledFuture<?> scheduleWithFixedDelay(
      Runnable command, long initialDelay, long delay, TimeUnit unit) {
    return periodic(command, delay, unit);
  }

  private ScheduledFuture<?> periodic(Runnable command, long period, TimeUnit unit) {
    Job job = new Job(command, unit.toNanos(period));
    jobs.add(job);
    return job;
  }

  @Override
  public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
    throw new UnsupportedOperationException("schedule");
  }

  @Override
  public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
    throw new UnsupportedOperationException("schedule");
  }

  @Override
  public void shutdown() {
    throw new UnsupportedOperationException("shutdown");
  }

  @Override
  public List<Runnable> shutdownNow() {
    throw new UnsupportedOperationException("shutdownNow");
  }

  @Override
  public boolean isShutdown() {
    return false;
  }

  @Override
  public boolean isTerminated() {
    return false;
  }

  @Override
  public boolean awaitTermination(long timeout, TimeUnit unit) {
    throw new UnsupportedOperationException("awaitTermination");
  }

  @Override
  public void execute(Runnable command) {
    throw new UnsupportedOperationException("execute");
  }

  /** A periodic job; it is done only once cancelled. */
  private static final class Job implements ScheduledFuture<Object> {

    private final Runnable command;
    private final long periodNanos;
    private volatile boolean cancelled;

    Job(Runnable command, long periodNanos) {
      this.command = command;
      this.periodNanos = periodNanos;
    }

    @Override
    public long getDelay(TimeUnit unit) {
      return unit.convert(periodNanos, TimeUnit.NANOSECONDS);
    }

    @Override
    public int compareTo(Delayed other) {
      return Long.compare(getDelay(TimeUnit.NANOSECONDS), other.getDelay(TimeUnit.NANOSECONDS));
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
      cancelled = true;
      return true;
    }

    @Override
    public boolean isCancelled() {
      return cancelled;
    }

    @Override
    public boolean isDone() {
      return isCancelled();
    }

    @Override
    public Object get() {
      throw new UnsupportedOperationException("get");
    }

    @Override
    public Object get(long timeout, TimeUnit unit) {
      throw new UnsupportedOperationException("get");
    }
  }
}
