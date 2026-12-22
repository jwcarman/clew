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
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Writes an event when the caller's transaction commits, and at once outside one. A transaction's
 * events go to the store in one batch: in the transaction, just before it commits, if the store
 * {@linkplain EventStore#joinsTransactions joins} it, so that a store that fails fails the
 * transaction; else after the commit, when a failure can only be logged.
 *
 * <p>An event published while the transaction ends, by another synchronization, is written in the
 * transaction if the batch has just been, and otherwise after the commit.
 */
final class TransactionalEventWriter implements EventWriter {

  private static final Logger LOG = LoggerFactory.getLogger(TransactionalEventWriter.class);

  private final ObjectProvider<EventStore> store;

  TransactionalEventWriter(ObjectProvider<EventStore> store) {
    this.store = store;
  }

  @Override
  public void write(EventAppender appender, NewEvent event) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      appender.append(List.of(event));
    } else if (TransactionSynchronizationManager.isSynchronizationActive()) {
      current(appender).add(event);
    } else {
      // Spring is calling the afterCompletion callbacks: it takes no more synchronizations.
      appendAfterwards(appender, List.of(event), joins());
    }
  }

  private boolean joins() {
    return store.getObject().joinsTransactions();
  }

  /** The current transaction's events. Spring sets them aside while another transaction runs. */
  private TransactionEvents current(EventAppender appender) {
    for (TransactionSynchronization found :
        TransactionSynchronizationManager.getSynchronizations()) {
      if (found instanceof TransactionEvents events) {
        return events;
      }
    }
    TransactionEvents events = new TransactionEvents(appender, joins());
    TransactionSynchronizationManager.registerSynchronization(events);
    return events;
  }

  /**
   * Appends events once the transaction has ended, and logs a failure. The transaction's resources
   * are still bound to this thread, and nothing written to them now is sure to be committed, so a
   * store that would join them is called on a thread of its own.
   */
  private static void appendAfterwards(
      EventAppender appender, List<NewEvent> events, boolean joins) {
    if (!joins) {
      appendOrLog(appender, events);
      return;
    }
    Thread thread =
        Thread.ofVirtual().name("clew-event-append").start(() -> appendOrLog(appender, events));
    try {
      thread.join();
    } catch (InterruptedException _) {
      // The append goes on without its caller.
      Thread.currentThread().interrupt();
    }
  }

  private static void appendOrLog(EventAppender appender, List<NewEvent> events) {
    try {
      appender.append(events);
    } catch (RuntimeException e) {
      for (NewEvent event : events) {
        LOG.error(
            "Event '{}' (id {}) was not stored: {}",
            event.name(),
            LogSafe.clientString(event.eventId()),
            e.getClass().getName());
      }
      // The message may quote a payload, so it stays out of the error.
      LOG.debug("The store refused {} events after the commit", events.size(), e);
    }
  }

  /**
   * The events of one transaction. Spring calls it last among the synchronizations without an
   * order, so the locks a store takes are held only briefly.
   */
  private static final class TransactionEvents implements TransactionSynchronization {

    private final EventAppender appender;
    private final boolean joins;
    private final List<NewEvent> held = new ArrayList<>();

    /** Whether the batch is written and the transaction still takes more. */
    private boolean writing;

    TransactionEvents(EventAppender appender, boolean joins) {
      this.appender = appender;
      this.joins = joins;
    }

    void add(NewEvent event) {
      if (writing) {
        appender.append(List.of(event));
      } else {
        held.add(event);
      }
    }

    @Override
    public void beforeCommit(boolean readOnly) {
      if (joins) {
        appender.append(held);
        held.clear();
        writing = true;
      }
    }

    @Override
    public void beforeCompletion() {
      writing = false;
    }

    /** Not {@code afterCommit}, which Spring skips when another synchronization's throws. */
    @Override
    public void afterCompletion(int status) {
      if (status == STATUS_COMMITTED && !held.isEmpty()) {
        appendAfterwards(appender, held, joins);
      }
    }
  }
}
