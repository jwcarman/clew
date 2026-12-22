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

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.util.function.Consumer;

/** An entity that publishes from a callback, which Hibernate calls while it flushes. */
@Entity
@Table(name = "shipment")
class Shipment {

  @Id private String id;
  private String state;
  @Transient private Consumer<String> callback;

  protected Shipment() {}

  Shipment(String id) {
    this.id = id;
    this.state = "new";
  }

  void change(String state, Consumer<String> callback) {
    this.state = state;
    this.callback = callback;
  }

  @PreUpdate
  void beforeUpdate() {
    callback.accept(state);
  }
}
