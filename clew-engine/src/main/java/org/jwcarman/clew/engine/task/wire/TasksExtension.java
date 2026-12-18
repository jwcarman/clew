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

package org.jwcarman.clew.engine.task.wire;

import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** The {@code io.modelcontextprotocol/tasks} extension, as a client declares it per request. */
public final class TasksExtension {

  /** The extension's ID, its key under a client's {@code extensions}. */
  public static final String ID = "io.modelcontextprotocol/tasks";

  private static final String EXTENSIONS = "extensions";

  private TasksExtension() {}

  /**
   * Whether the client capabilities declare the extension: {@code extensions[ID]} is an object.
   *
   * @param clientCapabilities the request's client capabilities, or null for none
   */
  public static boolean declared(ObjectNode clientCapabilities) {
    return clientCapabilities != null
        && clientCapabilities.get(EXTENSIONS) instanceof ObjectNode extensions
        && extensions.get(ID) instanceof ObjectNode;
  }

  /**
   * The error for a client that did not declare the extension: -32021 {@code Missing required
   * client capability}, whose data names the extension under {@code requiredCapabilities}. Each
   * call builds new data.
   */
  public static JsonRpcException.ProtocolError missing() {
    ObjectNode data = JsonNodeFactory.instance.objectNode();
    data.putObject("requiredCapabilities").putObject(EXTENSIONS).putObject(ID);
    return new JsonRpcException.ProtocolError(
        ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY, "Missing required client capability", data);
  }
}
