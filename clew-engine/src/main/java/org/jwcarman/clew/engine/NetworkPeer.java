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
package org.jwcarman.clew.engine;

/**
 * What a transport knows of the network peer of a request: the application protocol it arrived in
 * and, where the transport has one, the client's address. Stdio has no peer.
 *
 * <p>The client's address is personal data: the engine hands it to an observation only when it is
 * told to record it.
 *
 * @param protocolName {@code network.protocol.name}, such as {@code http}
 * @param protocolVersion {@code network.protocol.version}, such as {@code 1.1} or {@code 2}; null
 *     if it is unknown
 * @param clientAddress the client's address; null for none
 * @param clientPort the client's port; 0 when there is no address
 */
public record NetworkPeer(
    String protocolName, String protocolVersion, String clientAddress, int clientPort) {

  private static final String HTTP = "http";
  private static final String HTTP_PREFIX = "HTTP/";
  private static final String TRAILING_ZERO = ".0";

  /**
   * The peer of an HTTP request.
   *
   * @param servletProtocol the request's protocol, as {@code HTTP/1.1}; the version is the part
   *     after {@code HTTP/}, with a trailing {@code .0} dropped from version 2 and later, as the
   *     OpenTelemetry conventions write them ({@code 1.1}, {@code 1.0}, {@code 2}, {@code 3}). Null
   *     or anything but {@code HTTP/...} leaves the version null
   * @param remoteAddr the client's address, or the real client's behind a forwarding header the
   *     container honours
   * @param remotePort the client's port
   * @return the peer
   */
  public static NetworkPeer http(String servletProtocol, String remoteAddr, int remotePort) {
    return new NetworkPeer(HTTP, httpVersion(servletProtocol), remoteAddr, remotePort);
  }

  /** Returns this peer without the client's address and port. */
  public NetworkPeer withoutClient() {
    return new NetworkPeer(protocolName, protocolVersion, null, 0);
  }

  private static String httpVersion(String servletProtocol) {
    if (servletProtocol == null || !servletProtocol.startsWith(HTTP_PREFIX)) {
      return null;
    }
    String version = servletProtocol.substring(HTTP_PREFIX.length());
    boolean later = !version.isEmpty() && version.charAt(0) >= '2';
    return later && version.endsWith(TRAILING_ZERO)
        ? version.substring(0, version.length() - TRAILING_ZERO.length())
        : version;
  }
}
