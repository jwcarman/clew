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
package org.jwcarman.clew.oauth2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenErrorCodes;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HeaderOnlyBearerTokenResolverTest {

  private final HeaderOnlyBearerTokenResolver resolver = new HeaderOnlyBearerTokenResolver();

  private static MockHttpServletRequest request(String method, String header, String query) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, "/mcp");
    if (header != null) {
      request.addHeader("Authorization", "Bearer " + header);
    }
    request.setQueryString(query);
    return request;
  }

  @Nested
  class The_header {

    @Test
    void holds_the_token() {
      assertThat(resolver.resolve(request("POST", "abc", null))).isEqualTo("abc");
    }

    @Test
    void absent_means_no_token() {
      assertThat(resolver.resolve(request("POST", null, null))).isNull();
    }
  }

  @Nested
  class The_query {

    @ParameterizedTest
    @ValueSource(strings = {"GET", "POST"})
    void is_never_read_for_a_token(String method) {
      MockHttpServletRequest request = request(method, null, "access_token=abc");
      request.addParameter("access_token", "abc");

      assertThat(resolver.resolve(request)).isNull();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "access_token=abc",
          "a=1&access_token=abc",
          "access_token",
          "access%5Ftoken=abc",
          "%zz&access_token=abc"
        })
    void beside_a_header_token_is_an_invalid_request(String query) {
      MockHttpServletRequest request = request("POST", "abc", query);

      assertThatThrownBy(() -> resolver.resolve(request))
          .isInstanceOfSatisfying(
              OAuth2AuthenticationException.class,
              e ->
                  assertThat(e.getError().getErrorCode())
                      .isEqualTo(BearerTokenErrorCodes.INVALID_REQUEST));
    }

    @ParameterizedTest
    @ValueSource(strings = {"access_tokens=1", "x=access_token", "%zz", "", "&&"})
    void without_the_parameter_leaves_the_header_token(String query) {
      assertThat(resolver.resolve(request("POST", "abc", query))).isEqualTo("abc");
    }
  }
}
