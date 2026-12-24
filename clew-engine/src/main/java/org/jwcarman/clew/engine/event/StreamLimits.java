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

import java.time.Duration;

/**
 * How many streams one node keeps open, for how long, and how quiet they may be.
 *
 * @param heartbeat how long a stream is quiet before it sends a heartbeat, which is also the
 *     longest that a client may ask for; at least {@link #LEAST_HEARTBEAT}
 * @param maxDuration the longest a stream stays open; each gets up to a tenth less at random
 * @param maxStreams the most streams open at once
 * @param maxStreamsPerCaller the most of them that one identified caller may have; anonymous
 *     callers cannot be told apart, so it does not apply to them
 * @param maxCatchUps the most streams that read the store for themselves at the same time
 */
public record StreamLimits(
    Duration heartbeat,
    Duration maxDuration,
    int maxStreams,
    int maxStreamsPerCaller,
    int maxCatchUps) {

  /** The shortest heartbeat a client gets, whatever it asks for. */
  public static final Duration LEAST_HEARTBEAT = Duration.ofSeconds(5);
}
