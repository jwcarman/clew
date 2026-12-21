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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The {@code io.modelcontextprotocol/ui} extension, as a client declares it per request. */
public final class AppsExtension {

  /** The extension's ID, its key under a client's {@code extensions}. */
  public static final String ID = "io.modelcontextprotocol/ui";

  /** The MIME type of a view, and the one a client lists under {@code mimeTypes} to render it. */
  public static final String MIME_TYPE = "text/html;profile=mcp-app";

  private AppsExtension() {}

  /**
   * Whether the client renders views: {@code extensions[ID]} is an object whose {@code mimeTypes}
   * is an array containing {@link #MIME_TYPE}. Anything else, a shape the extension does not define
   * included, counts as not supporting views.
   *
   * @param clientCapabilities the request's client capabilities, or null for none
   */
  public static boolean supports(ObjectNode clientCapabilities) {
    if (clientCapabilities == null
        || !(clientCapabilities.get("extensions") instanceof ObjectNode extensions)
        || !(extensions.get(ID) instanceof ObjectNode extension)
        || !(extension.get("mimeTypes") instanceof ArrayNode mimeTypes)) {
      return false;
    }
    for (JsonNode mimeType : mimeTypes) {
      if (mimeType.isString() && MIME_TYPE.equals(mimeType.asString())) {
        return true;
      }
    }
    return false;
  }
}
