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
package org.jwcarman.clew.autoconfigure.task.redis;

import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The Redis task store's configuration properties, bound from {@code clew.tasks.redis.}. They are
 * not part of {@link ClewProperties} so that the store's settings stay out of {@link
 * ClewProperties.Tasks}.
 *
 * @param keyPrefix what every Redis key of the task store starts with; {@code {clew:tasks}:} by
 *     default. It carries a Redis Cluster hash tag, so all the store's keys share one slot; a
 *     prefix without one is wrapped in braces
 */
@ConfigurationProperties("clew.tasks.redis")
public record ClewRedisTaskStoreProperties(@DefaultValue("{clew:tasks}:") String keyPrefix) {}
