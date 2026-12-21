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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The {@code _meta.ui} of an MCP Apps view: the content security policy, the permissions, the
 * sandbox domain and the border preference. A {@code null} field is not written, and the host
 * applies the spec's restrictive defaults.
 *
 * <p>Set it on a method view's content with {@code TextResourceContents.withUi(AppViewMeta)}.
 *
 * @param csp the content security policy additions, or {@code null}
 * @param permissions the permissions the view asks for, written as one empty object each in
 *     declaration order of {@link AppPermission}, or {@code null}
 * @param domain the host-specific sandbox domain, or {@code null}
 * @param prefersBorder whether the view prefers a border, or {@code null} for no preference
 */
@JsonInclude(Include.NON_NULL)
public record AppViewMeta(
    Csp csp, @JsonIgnore Set<AppPermission> permissions, String domain, Boolean prefersBorder) {

  /** Returns metadata with nothing set. */
  public static AppViewMeta empty() {
    return new AppViewMeta(null, null, null, null);
  }

  /** Returns whether nothing is set, so there is nothing to write. */
  @JsonIgnore
  public boolean isEmpty() {
    return csp == null
        && (permissions == null || permissions.isEmpty())
        && domain == null
        && prefersBorder == null;
  }

  /**
   * The wire form of {@link #permissions()}: an empty object per permission, in enum order. Empty
   * when there are none, and then not written.
   */
  @JsonProperty("permissions")
  @JsonInclude(Include.NON_EMPTY)
  Map<String, Map<String, Object>> permissionsWire() {
    if (permissions == null || permissions.isEmpty()) {
      return Map.of();
    }
    Map<String, Map<String, Object>> wire = new LinkedHashMap<>();
    for (AppPermission permission : AppPermission.values()) {
      if (permissions.contains(permission)) {
        wire.put(permission.wireName(), Map.of());
      }
    }
    return wire;
  }

  /**
   * The content security policy additions of a view; an empty list is not written.
   *
   * @param connectDomains origins the view may connect to
   * @param resourceDomains origins the view may load resources from
   * @param frameDomains origins the view may embed as frames
   * @param baseUriDomains origins allowed as the view's base URI
   */
  @JsonInclude(Include.NON_EMPTY)
  public record Csp(
      List<String> connectDomains,
      List<String> resourceDomains,
      List<String> frameDomains,
      List<String> baseUriDomains) {}
}
