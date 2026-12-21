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
package org.jwcarman.clew.engine.apps;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.model.apps.AppViewMeta;

/**
 * What the handlers need to know about the views: whom the listing shows app-only tools to, the URI
 * each view is served under, and each view's resolved metadata. A view is keyed by its plain URI,
 * the one a tool links to.
 */
public final class AppViews {

  private static final AppViews NONE = new AppViews(AppListing.FILTERED, Map.of(), Map.of());

  private final AppListing listing;
  private final Map<String, String> servedUris;
  private final Map<String, AppViewMeta> meta;

  /**
   * Creates the views' description.
   *
   * @param listing whom the listing shows app-only tools to
   * @param servedUris each plain view URI mapped to the URI it is served under: itself unless
   *     versioned
   * @param meta each plain view URI mapped to its resolved metadata
   */
  public AppViews(
      AppListing listing, Map<String, String> servedUris, Map<String, AppViewMeta> meta) {
    this.listing = Objects.requireNonNull(listing, "listing");
    this.servedUris = Map.copyOf(servedUris);
    this.meta = Map.copyOf(meta);
  }

  /** Returns the description of a server with no views. */
  public static AppViews none() {
    return NONE;
  }

  /** Returns whom the listing shows app-only tools to. */
  public AppListing listing() {
    return listing;
  }

  /**
   * Returns the URI the view is served under.
   *
   * @param plainUri the view's plain URI, as a tool links to it
   * @return the served URI, or {@code plainUri} when the view is not versioned or not known
   */
  public String servedUri(String plainUri) {
    return servedUris.getOrDefault(plainUri, plainUri);
  }

  /**
   * Returns the view's resolved metadata.
   *
   * @param plainUri the view's plain URI
   */
  public Optional<AppViewMeta> meta(String plainUri) {
    return Optional.ofNullable(meta.get(plainUri));
  }

  /** Returns whether no view is described. */
  public boolean isEmpty() {
    return servedUris.isEmpty() && meta.isEmpty();
  }
}
