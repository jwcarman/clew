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

package org.jwcarman.clew.examples.secured;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.Hint;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Trail tools guarded by Spring's own {@code @PreAuthorize}. Spring Security turns each scope in
 * the token into a {@code SCOPE_} authority, and the {@code @EnableMethodSecurity} proxy on {@link
 * TrailheadSecuredApp} applies the annotations.
 */
@Component
public class RangerTools {

  /** Any client with {@code trails:read}. The report names the client that asked for it. */
  @PreAuthorize("hasAuthority('SCOPE_trails:read')")
  @ClewTool(description = "Reports a trail's condition", readOnly = Hint.TRUE)
  public String trailReport(
      @Schema(description = "A trail id, such as fernhollow-loop") String trailId,
      ClewToolContext ctx) {
    return "%s: clear and dry. Reported to %s".formatted(trailId, client(ctx));
  }

  /**
   * Rangers only. A caller without {@code trails:write} does not see it in {@code tools/list}, and
   * calling it gets the same error as a tool that does not exist.
   */
  @PreAuthorize("hasAuthority('SCOPE_trails:write')")
  @ClewTool(description = "Closes a trail")
  public String closeTrail(
      @Schema(description = "A trail id, such as fernhollow-loop") String trailId,
      @Schema(description = "Why the trail is closed") String reason) {
    return "%s is closed: %s".formatted(trailId, reason);
  }

  /**
   * Depends on an argument: a caller may sign only as itself. {@code @Secured} has no argument, so
   * it still hides the tool from a token without {@code trails:read}. The {@code @PreAuthorize}
   * uses {@code #signer}, which cannot be decided for a list: every caller with the scope sees the
   * tool, and a call that signs as someone else is refused with -32001 Forbidden.
   *
   * <p>The owner is {@code authentication.name}, the token's {@code sub}, which is unique within
   * its issuer. Never use {@code azp} for ownership: it names the client application, which every
   * user of that application shares. Nor {@code preferred_username}, which can change.
   */
  @Secured("SCOPE_trails:read")
  @PreAuthorize("#signer == authentication.name")
  @ClewTool(description = "Signs a trail's logbook in your own name")
  public String signLogbook(
      @Schema(description = "A trail id, such as fernhollow-loop") String trailId,
      @Schema(description = "Your subject (the sub of your token)") String signer) {
    return "%s signed the logbook at %s".formatted(signer, trailId);
  }

  /**
   * Rangers only, as a task. Every run, resume and takeover goes through Spring's proxy as the
   * caller rebuilt from the claims in {@code clew.oauth2.identity-claims}, so {@code
   * hasAuthority('SCOPE_trails:write')} is decided again on each run. Without {@code scope} listed
   * there, the task fails with -32001.
   */
  @ClewTask
  @PreAuthorize("hasAuthority('SCOPE_trails:write')")
  @ClewTool(description = "Surveys a trail, as a task")
  public String surveyTrail(
      @Schema(description = "A trail id, such as fernhollow-loop") String trailId,
      ClewToolContext ctx) {
    String client = client(ctx);
    return ctx.step(
        "survey",
        String.class,
        () -> "%s surveyed by %s with %s".formatted(trailId, client, scopes()));
  }

  /**
   * The client application the caller came through, the token's {@code azp}: fine for saying which
   * client, never for ownership. A claim that is absent, or not a string, reads as empty.
   */
  private static String client(ClewToolContext ctx) {
    return ctx.identity().claims().getString("azp").orElse("an unknown client");
  }

  /**
   * The {@code SCOPE_} authorities of the caller in the current security context. A gated handler
   * always has one; anywhere else, check for none.
   */
  private static String scopes() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (caller == null) {
      return "no caller";
    }
    return caller.getAuthorities().stream()
        .map(GrantedAuthority::getAuthority)
        .filter(authority -> authority.startsWith("SCOPE_"))
        .sorted()
        .collect(Collectors.joining(", "));
  }
}
