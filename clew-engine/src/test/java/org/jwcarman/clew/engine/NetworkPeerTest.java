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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NetworkPeerTest {

  @ParameterizedTest
  @CsvSource({"HTTP/1.1,1.1", "HTTP/1.0,1.0", "HTTP/2.0,2", "HTTP/3,3", "HTTP/3.0,3"})
  void http_versions_are_normalised(String servletProtocol, String version) {
    NetworkPeer peer = NetworkPeer.http(servletProtocol, "10.0.0.7", 51234);

    assertThat(peer.protocolName()).isEqualTo("http");
    assertThat(peer.protocolVersion()).isEqualTo(version);
    assertThat(peer.clientAddress()).isEqualTo("10.0.0.7");
    assertThat(peer.clientPort()).isEqualTo(51234);
  }

  @Test
  void an_unrecognised_protocol_has_no_version() {
    assertThat(NetworkPeer.http(null, "10.0.0.7", 1).protocolVersion()).isNull();
    assertThat(NetworkPeer.http("SPDY", "10.0.0.7", 1).protocolVersion()).isNull();
  }

  @Test
  void without_client_drops_address_and_port() {
    NetworkPeer bare = NetworkPeer.http("HTTP/1.1", "10.0.0.7", 51234).withoutClient();

    assertThat(bare.protocolName()).isEqualTo("http");
    assertThat(bare.protocolVersion()).isEqualTo("1.1");
    assertThat(bare.clientAddress()).isNull();
    assertThat(bare.clientPort()).isZero();
  }
}
