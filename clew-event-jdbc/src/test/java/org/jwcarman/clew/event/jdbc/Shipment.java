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
package org.jwcarman.clew.event.jdbc;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** An entity of the application's, which Hibernate writes when its transaction is flushed. */
@Entity
@Table(name = "shipment")
class Shipment {

  @Id private String id;
  private String state;

  protected Shipment() {}

  Shipment(String id, String state) {
    this.id = id;
    this.state = state;
  }

  String state() {
    return state;
  }

  void setState(String state) {
    this.state = state;
  }
}
