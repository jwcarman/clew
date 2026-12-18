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

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Delayed;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * A scheduler that runs nothing by itself: it keeps each one-shot job, and {@link #beat()} runs
 * every job not yet run or cancelled, once, on the calling thread. As a real scheduled executor
 * does, a job that throws keeps what it threw in its future: the throw never reaches the caller of
 * {@link #beat()}.
 */
final class ManualHeartbeat extends AbstractExecutorService implements ScheduledExecutorService {

  private final List<Job> jobs = new CopyOnWriteArrayList<>();

  /** Runs every job that is due, once; a job scheduled by one of them waits for the next beat. */
  void beat() {
    for (Job job : List.copyOf(jobs)) {
      if (job.due()) {
        job.run();
      }
    }
  }

  /** The delay of each job scheduled so far, in nanoseconds. */
  List<Long> delaysNanos() {
    return jobs.stream().map(job -> job.delayNanos).toList();
  }

  /** Whether no job scheduled so far is left to run: each one has run once or been cancelled. */
  boolean allCancelled() {
    return jobs.stream().noneMatch(Job::due);
  }

  @Override
  public ScheduledFuture<?> scheduleAtFixedRate(
      Runnable command, long initialDelay, long period, TimeUnit unit) {
    throw new UnsupportedOperationException("scheduleAtFixedRate");
  }

  @Override
  public ScheduledFuture<?> scheduleWithFixedDelay(
      Runnable command, long initialDelay, long delay, TimeUnit unit) {
    throw new UnsupportedOperationException("scheduleWithFixedDelay");
  }

  @Override
  public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
    Job job = new Job(command, unit.toNanos(delay));
    jobs.add(job);
    return job;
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

  /** A one-shot job; it is done once it has run or been cancelled. */
  private static final class Job implements ScheduledFuture<Object> {

    private final Runnable command;
    private final long delayNanos;
    private volatile boolean cancelled;
    private volatile boolean finished;

    Job(Runnable command, long delayNanos) {
      this.command = command;
      this.delayNanos = delayNanos;
    }

    boolean due() {
      return !cancelled && !finished;
    }

    /** Runs the command once, as a FutureTask would: what it throws stays in the task. */
    void run() {
      finished = true;
      new FutureTask<>(command, null).run();
    }

    @Override
    public long getDelay(TimeUnit unit) {
      return unit.convert(delayNanos, TimeUnit.NANOSECONDS);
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
      return !due();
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
