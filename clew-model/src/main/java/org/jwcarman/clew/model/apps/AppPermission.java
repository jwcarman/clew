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
package org.jwcarman.clew.model.apps;

/**
 * A browser permission a view may ask its host to grant, written under {@code _meta.ui.permissions}
 * as an empty object named by {@link #wireName()}. The constants are declared in the order they are
 * written.
 */
public enum AppPermission {
  /** Camera access; sent as {@code camera}. */
  CAMERA("camera"),
  /** Microphone access; sent as {@code microphone}. */
  MICROPHONE("microphone"),
  /** Geolocation access; sent as {@code geolocation}. */
  GEOLOCATION("geolocation"),
  /** Clipboard write access; sent as {@code clipboardWrite}. */
  CLIPBOARD_WRITE("clipboardWrite");

  private final String wireName;

  AppPermission(String wireName) {
    this.wireName = wireName;
  }

  /** Returns the name written on the wire. */
  public String wireName() {
    return wireName;
  }
}
