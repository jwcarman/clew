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

package org.jwcarman.clew.autoconfigure;

/**
 * How clients reach the server, as the startup banner shows it. A transport's auto-configuration
 * contributes one; without one the banner says the server is engine only.
 *
 * @param description the transport and where it is served, such as {@code Streamable HTTP at /mcp}
 */
public record BannerTransport(String description) {

  /** The description when no transport contributes one. */
  static final BannerTransport ENGINE_ONLY = new BannerTransport("engine only");
}
