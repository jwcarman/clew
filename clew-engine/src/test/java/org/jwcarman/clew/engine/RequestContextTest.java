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

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RequestContextTest {

  private static final RequestMeta META =
      new RequestMeta("2026-07-28", JsonNodeFactory.instance.objectNode(), null);

  private static final ClewIdentity ADA = new ClewIdentity(null, "ada", ClewClaims.NONE);

  @Nested
  class Construction {

    @Test
    void of_has_no_principal_and_empty_maps() {
      RequestContext ctx = RequestContext.of(META);

      assertThat(ctx.meta()).isSameAs(META);
      assertThat(ctx.principal()).isNull();
      assertThat(ctx.paramHeaders()).isEmpty();
      assertThat(ctx.attributes()).isEmpty();
    }

    @Test
    void null_maps_become_empty() {
      RequestContext ctx = new RequestContext(META, null, null, null);

      assertThat(ctx.paramHeaders()).isEmpty();
      assertThat(ctx.attributes()).isEmpty();
    }

    @Test
    void maps_are_copied() {
      Map<String, String> headers = new HashMap<>(Map.of("Region", "us"));
      Map<String, Object> attributes = new HashMap<>(Map.of("k", "v"));

      RequestContext ctx = new RequestContext(META, null, headers, attributes);
      headers.clear();
      attributes.clear();

      assertThat(ctx.paramHeaders()).containsExactly(Map.entry("Region", "us"));
      assertThat(ctx.attributes()).containsExactly(Map.entry("k", "v"));
    }
  }

  @Nested
  class Identity {

    @Test
    void of_is_anonymous() {
      assertThat(RequestContext.of(META).identity()).isSameAs(ClewIdentity.ANONYMOUS);
    }

    @Test
    void a_null_identity_becomes_anonymous() {
      RequestContext ctx = new RequestContext(META, null, null, null);

      assertThat(ctx.identity()).isSameAs(ClewIdentity.ANONYMOUS);
      assertThat(ctx.principal()).isNull();
    }

    @Test
    void the_principal_is_the_identity_key() {
      ClewIdentity identity = new ClewIdentity("https://kc/realms/a", "u1", ClewClaims.NONE);

      RequestContext ctx = RequestContext.of(META).withIdentity(identity);

      assertThat(ctx.principal()).isEqualTo(identity.key());
    }
  }

  @Nested
  class Withers {

    @Test
    void with_identity_returns_a_copy_with_the_identity() {
      RequestContext ctx = RequestContext.of(META);

      RequestContext named = ctx.withIdentity(ADA);

      assertThat(named.identity()).isSameAs(ADA);
      assertThat(named.principal()).isEqualTo("[null,\"ada\"]");
      assertThat(named.meta()).isSameAs(META);
      assertThat(ctx.identity()).isSameAs(ClewIdentity.ANONYMOUS);
    }

    @Test
    void with_param_headers_returns_a_copy_with_the_headers() {
      RequestContext ctx = RequestContext.of(META).withIdentity(ADA);

      RequestContext withHeaders = ctx.withParamHeaders(Map.of("Region", "us"));

      assertThat(withHeaders.paramHeaders()).containsExactly(Map.entry("Region", "us"));
      assertThat(withHeaders.identity()).isSameAs(ADA);
      assertThat(ctx.paramHeaders()).isEmpty();
    }
  }

  @Nested
  class Headers {

    @Test
    void contexts_carry_headers_by_default() {
      assertThat(RequestContext.of(META).carriesHeaders()).isTrue();
      assertThat(new RequestContext(META, null, null, null).carriesHeaders()).isTrue();
    }

    @Test
    void without_headers_returns_a_copy_that_carries_none() {
      RequestContext ctx =
          RequestContext.of(META).withIdentity(ADA).withParamHeaders(Map.of("r", "us"));

      RequestContext bare = ctx.withoutHeaders();

      assertThat(bare.carriesHeaders()).isFalse();
      assertThat(bare.paramHeaders()).isEmpty();
      assertThat(bare.identity()).isSameAs(ADA);
      assertThat(bare.meta()).isSameAs(META);
      assertThat(ctx.carriesHeaders()).isTrue();
    }

    @Test
    void copies_keep_whether_headers_are_carried() {
      RequestContext bare = RequestContext.of(META).withoutHeaders();

      assertThat(bare.withIdentity(ADA).carriesHeaders()).isFalse();
    }
  }

  @Nested
  class Protocol_version {

    @Test
    void comes_from_the_meta() {
      assertThat(RequestContext.of(META).protocolVersion()).isEqualTo("2026-07-28");
    }

    @Test
    void is_null_without_a_meta() {
      assertThat(RequestContext.of(null).protocolVersion()).isNull();
    }
  }

  @Nested
  class Request_id {

    private final JsonNode id = JsonNodeFactory.instance.stringNode("r-1");

    @Test
    void a_context_has_no_request_id_unless_given_one() {
      assertThat(RequestContext.of(META).requestId()).isNull();
      assertThat(new RequestContext(META, null, null, null, true).requestId()).isNull();
    }

    @Test
    void with_request_id_sets_it_and_the_other_withers_keep_it() {
      RequestContext ctx = RequestContext.of(META).withRequestId(id);

      assertThat(ctx.requestId()).isSameAs(id);
      assertThat(ctx.withIdentity(ADA).requestId()).isSameAs(id);
      assertThat(ctx.withParamHeaders(Map.of("r", "us")).requestId()).isSameAs(id);
      assertThat(ctx.withoutHeaders().requestId()).isSameAs(id);
      assertThat(ctx.withPeer(null).requestId()).isSameAs(id);
    }
  }

  @Nested
  class Peer {

    private final NetworkPeer peer = NetworkPeer.http("HTTP/1.1", "10.0.0.7", 51234);

    @Test
    void a_context_has_no_peer_unless_given_one() {
      assertThat(RequestContext.of(META).peer()).isNull();
      assertThat(new RequestContext(META, null, null, null).peer()).isNull();
      assertThat(new RequestContext(META, null, null, null, true).peer()).isNull();
    }

    @Test
    void with_peer_sets_it_and_the_other_withers_keep_it() {
      RequestContext ctx = RequestContext.of(META).withPeer(peer);

      assertThat(ctx.peer()).isSameAs(peer);
      assertThat(ctx.withIdentity(ADA).peer()).isSameAs(peer);
      assertThat(ctx.withParamHeaders(Map.of("r", "us")).peer()).isSameAs(peer);
      assertThat(ctx.withoutHeaders().peer()).isSameAs(peer);
    }
  }

  @Nested
  class Credential_expiry {

    private final Instant expiry = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void a_context_has_none_unless_given_one() {
      assertThat(RequestContext.of(META).credentialExpiry()).isNull();
      assertThat(new RequestContext(META, null, null, null, true).credentialExpiry()).isNull();
    }

    @Test
    void with_credential_expiry_sets_it_and_the_other_withers_keep_it() {
      RequestContext ctx = RequestContext.of(META).withCredentialExpiry(expiry);

      assertThat(ctx.credentialExpiry()).isEqualTo(expiry);
      assertThat(ctx.withIdentity(ADA).credentialExpiry()).isEqualTo(expiry);
      assertThat(ctx.withParamHeaders(Map.of("r", "us")).credentialExpiry()).isEqualTo(expiry);
      assertThat(ctx.withoutHeaders().credentialExpiry()).isEqualTo(expiry);
      assertThat(ctx.withPeer(null).credentialExpiry()).isEqualTo(expiry);
      assertThat(ctx.withRequestId(null).credentialExpiry()).isEqualTo(expiry);
    }
  }
}
