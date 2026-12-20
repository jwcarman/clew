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

import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskStore;
import tools.jackson.databind.node.ArrayNode;

/**
 * A node's task store whose journal writes wait at the node's {@value Probe#JOURNAL} gate before
 * they reach the store, as a write stalled by a long pause or a slow network would. The write holds
 * its execution's lock meanwhile, so the node's heartbeat cannot renew the lease, only owe the
 * write a renewal it makes once it returns, and the lease lapses; once another node takes the task
 * over, the stalled write is a zombie's. Everything that needs the lock waits for the stalled
 * write, renewals and releases included: a node that closes releases its leases under the same
 * lock. Each journal write the store refuses is counted in {@link Probe} as a run of {@value
 * Probe#REFUSED_JOURNAL}. Everything else goes to the store as it is.
 */
final class StallingTaskStore extends ForwardingTaskStore {

  private final String node;

  StallingTaskStore(String node, TaskStore store) {
    super(store);
    this.node = node;
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    Probe.stallJournal(node);
    boolean recorded = super.recordJournal(taskId, held, journal);
    if (!recorded) {
      Probe.ran(node, Probe.REFUSED_JOURNAL);
    }
    return recorded;
  }
}
