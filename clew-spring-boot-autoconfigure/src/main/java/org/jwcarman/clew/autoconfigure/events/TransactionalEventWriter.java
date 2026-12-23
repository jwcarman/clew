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
package org.jwcarman.clew.autoconfigure.events;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.NewEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Writes an event when the caller's transaction commits, and at once outside one. A transaction's
 * events go to the store in one batch, and those published by entity callbacks while it is written
 * in another: in the transaction, just before it commits, if the store {@linkplain
 * EventAppender#joinsTransactions joins} it, so that a store that fails fails the transaction; else
 * after the commit, when a failure can only be logged. The publisher waits for that write and still
 * holds the transaction's database connection, which Spring gives back only afterwards: while such
 * a store is down, publishers can use up the connection pool.
 *
 * <p>An event that another synchronization publishes after that batch, while the transaction ends,
 * is written after the commit. If the store joins transactions, that happens on another thread,
 * which nobody waits for, one write at a time: the event may be stored after the caller returns, in
 * any order among such events. Those not written yet wait in memory, without a limit, and are lost
 * if the JVM ends.
 */
final class TransactionalEventWriter implements EventWriter {

  private static final Logger LOG = LoggerFactory.getLogger(TransactionalEventWriter.class);

  /** Lets one late append run at a time, so that together they take one connection of the pool. */
  private static final Semaphore LATE_APPEND = new Semaphore(1, true);

  @Override
  public void write(EventAppender appender, NewEvent event) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      appender.append(List.of(event));
    } else if (TransactionSynchronizationManager.isSynchronizationActive()) {
      current(appender).held.add(event);
    } else {
      // Spring is calling the afterCompletion callbacks: it takes no more synchronizations.
      appendAfterwards(appender, List.of(event));
    }
  }

  /** The current transaction's events. Spring sets them aside while another transaction runs. */
  private static TransactionEvents current(EventAppender appender) {
    for (TransactionSynchronization found :
        TransactionSynchronizationManager.getSynchronizations()) {
      if (found instanceof TransactionEvents events) {
        return events;
      }
    }
    TransactionEvents events = new TransactionEvents(appender);
    TransactionSynchronizationManager.registerSynchronization(events);
    return events;
  }

  /**
   * Appends events once the transaction has ended, and logs a failure, after which some of them may
   * be stored all the same: a store that did not answer in time may have them. The transaction's
   * connection is still bound to this thread, and nothing written to it now is sure to be
   * committed, so a store that would join it is called on a thread of its own. Waiting for that
   * thread, which needs a second connection, could exhaust the pool.
   */
  private static void appendAfterwards(EventAppender appender, List<NewEvent> events) {
    if (appender.joinsTransactions()) {
      Thread.ofVirtual()
          .name("clew-event-append")
          .start(appender.underPublisher(() -> appendInTurn(appender, events)));
    } else {
      appendOrLog(appender, events);
    }
  }

  private static void appendInTurn(EventAppender appender, List<NewEvent> events) {
    LATE_APPEND.acquireUninterruptibly();
    try {
      appendOrLog(appender, events);
    } finally {
      LATE_APPEND.release();
    }
  }

  private static void appendOrLog(EventAppender appender, List<NewEvent> events) {
    try {
      appender.append(events);
    } catch (RuntimeException e) {
      log(events, "may not be stored: " + e.getClass().getName());
      // The message may quote a payload, so it stays out of the error.
      LOG.debug("The store refused {} events after the commit", events.size(), e);
    }
  }

  private static void log(List<NewEvent> events, String outcome) {
    for (NewEvent event : events) {
      LOG.error(
          "Event '{}' (id {}) {}", event.name(), LogSafe.clientString(event.eventId()), outcome);
    }
  }

  /** The events of one transaction that are not written yet. */
  private static final class TransactionEvents implements TransactionSynchronization {

    private final EventAppender appender;
    private final List<NewEvent> held = new ArrayList<>();

    TransactionEvents(EventAppender appender) {
      this.appender = appender;
    }

    /**
     * An append may flush entities, whose callbacks may publish, so it goes on until none did. A
     * callback that publishes and changes its own entity at every flush, which JPA forbids, never
     * lets it end.
     */
    @Override
    public void beforeCommit(boolean readOnly) {
      while (appender.joinsTransactions() && !held.isEmpty()) {
        List<NewEvent> batch = List.copyOf(held);
        held.clear();
        appender.append(batch);
      }
    }

    /** Not {@code afterCommit}, which Spring skips when another synchronization's throws. */
    @Override
    public void afterCompletion(int status) {
      if (held.isEmpty()) {
        return;
      }
      if (status == STATUS_COMMITTED) {
        appendAfterwards(appender, held);
      } else if (status == STATUS_UNKNOWN) {
        // Also what Spring reports to a transaction that joined one that had already ended.
        log(
            held,
            "was not stored: the transaction's outcome is unknown; to publish from an"
                + " AFTER_COMMIT listener, use a REQUIRES_NEW transaction");
      }
    }
  }
}
