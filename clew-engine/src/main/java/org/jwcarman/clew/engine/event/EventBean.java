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
package org.jwcarman.clew.engine.event;

import java.util.Objects;

/**
 * One of an event's beans, with what an integration knows of it from where it is declared.
 *
 * @param bean the finished bean, its proxy when it has one: the one that is called
 * @param beanClass the class its author wrote, not its proxy: messages name it, and the security
 *     annotations of an access bean are read from it
 * @param subscriptionType the {@code S} it is declared with
 */
public record EventBean<T>(T bean, Class<?> beanClass, Class<?> subscriptionType) {

  /** Requires all three. */
  public EventBean {
    Objects.requireNonNull(bean, "bean");
    Objects.requireNonNull(beanClass, "beanClass");
    Objects.requireNonNull(subscriptionType, "subscriptionType");
  }
}
