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
package org.jwcarman.clew.autoconfigure.stdio;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * The stdio transport's configuration properties, bound from {@code clew.stdio.}. They are checked
 * when the transport's settings are built.
 *
 * @param enabled whether the transport runs when {@code clew-stdio} is on the classpath; true by
 *     default, since adding the stdio starter is the opt-in
 * @param maxMessageBytes the longest line accepted; a longer one is answered with -32600. At most
 *     2147483646 bytes
 * @param shutdownGrace how long requests still running when standard input ends may take to answer
 *     before they are cancelled; must be positive
 */
@ConfigurationProperties("clew.stdio")
public record ClewStdioProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("4MB") DataSize maxMessageBytes,
    @DefaultValue("10s") Duration shutdownGrace) {}
