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
package org.jwcarman.clew.api;

/**
 * The theme an icon is meant for: whether a client should show it on a light or a dark background.
 * {@link #DEFAULT} states nothing: the theme is not sent and the client may show the icon on either
 * background. More constants may be added as the MCP specification adds themes.
 */
public enum Theme {
  /** Not stated: the theme is not sent. */
  DEFAULT,
  /** Meant for a light background; sent as {@code light}. */
  LIGHT,
  /** Meant for a dark background; sent as {@code dark}. */
  DARK
}
