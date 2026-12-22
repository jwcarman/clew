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

package org.jwcarman.clew.smoke;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.security.RolesAllowed;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Tools gated by Spring's method-security annotations, which the {@code @EnableMethodSecurity}
 * proxy on {@link SmokeApp} applies. Authorities are {@code PERM_} plus each scope.
 */
@Component
public class SmokeGuardedTools {

  @Secured("PERM_smoke:read")
  @ClewTool(description = "Reads the note")
  public String readNote() {
    return "the note";
  }

  /** A bean reference in the expression: {@code @smokePolicy} is {@link SmokeApp.SmokePolicy}. */
  @PreAuthorize("hasAuthority('PERM_smoke:write') and @smokePolicy.open()")
  @ClewTool(description = "Writes the note")
  public String writeNote(@Schema(description = "The note's text") String text) {
    return "wrote " + text;
  }

  /** Depends on an argument, so every caller sees it and a call as someone else is refused. */
  @PreAuthorize("#signer == authentication.name")
  @ClewTool(description = "Signs in your own name")
  public String sign(@Schema(description = "Your subject") String signer) {
    return "signed by " + signer;
  }

  /** Checked against the value it returns. */
  @PostAuthorize("returnObject == authentication.name")
  @ClewTool(description = "Returns the caller's subject")
  public String whoami(ClewToolContext ctx) {
    return ctx.identity().subject();
  }

  /**
   * Filtered on the way out: Spring clears and refills the list, so it is a new mutable one. The
   * unprefixed entry is there for the filter to drop.
   */
  @PostFilter("filterObject.startsWith('PERM_')")
  @ClewTool(description = "Lists the caller's authorities")
  public List<String> myAuthorities() {
    List<String> names = new ArrayList<>();
    names.add("internal");
    SecurityContextHolder.getContext()
        .getAuthentication()
        .getAuthorities()
        .forEach(authority -> names.add(authority.getAuthority()));
    return names;
  }

  /** JSR-250, for a role no token has. */
  @RolesAllowed("AUDITOR")
  @ClewTool(description = "Reads the audit log")
  public String auditLog() {
    return "the audit log";
  }

  /**
   * A gated task. Its run has no request, so clew rebuilds the caller from the {@code scope} claim
   * through {@link SmokeApp}'s converter; the step reports the {@code PERM_} authorities it holds.
   */
  @ClewTask
  @PreAuthorize("hasAuthority('PERM_smoke:write')")
  @ClewTool(description = "Seals the note, as a task")
  public String seal(ClewToolContext ctx) {
    return ctx.step("seal", String.class, SmokeGuardedTools::sealedAs);
  }

  private static String sealedAs() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (caller == null) {
      return "sealed by no caller";
    }
    return "sealed by %s with %s"
        .formatted(
            caller.getName(),
            caller.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .sorted()
                .collect(Collectors.joining(",")));
  }
}
