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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.springframework.mock.web.MockHttpServletRequest;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PrincipalIdentityResolverTest {

  private final ClewIdentityResolver resolver = ClewIdentityResolver.fromUserPrincipal();

  @Nested
  class Without_a_principal {

    @Test
    void the_identity_is_anonymous() {
      assertThat(resolver.resolve(new MockHttpServletRequest())).isSameAs(ClewIdentity.ANONYMOUS);
    }
  }

  @Nested
  class With_a_principal {

    @Test
    void the_principal_name_is_the_subject_with_no_issuer_or_claims() {
      MockHttpServletRequest request = new MockHttpServletRequest();
      request.setUserPrincipal(() -> "bob");

      assertThat(resolver.resolve(request)).isEqualTo(new ClewIdentity(null, "bob", Map.of()));
    }

    @Test
    void the_key_is_the_principal_name_with_no_issuer() {
      MockHttpServletRequest request = new MockHttpServletRequest();
      request.setUserPrincipal(() -> "bob");

      assertThat(resolver.resolve(request).key()).isEqualTo("[null,\"bob\"]");
    }
  }

  @Nested
  class Default_resolver {

    @Test
    void the_factory_returns_the_principal_resolver() {
      assertThat(ClewIdentityResolver.fromUserPrincipal())
          .isInstanceOf(PrincipalIdentityResolver.class);
    }
  }
}
