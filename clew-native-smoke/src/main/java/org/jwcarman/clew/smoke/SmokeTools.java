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
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.specular.TypeRef;
import org.springframework.stereotype.Component;

/**
 * Tools whose types reach the binding mapper only through a handler body: a step result, a {@link
 * TypeRef} step's element type and an elicited record. {@link SmokeBindings} registers them for a
 * native image.
 */
@Component
public class SmokeTools {

  /** A step result, named only in {@link #tally}'s body. */
  public record Receipt(String id, int total) {}

  /**
   * How the user feels: an enum component of {@link Answer}. A constant's {@code @Schema(title)} is
   * read reflectively from its field, so the native image must keep it.
   */
  public enum Mood {
    @Schema(title = "Calm")
    CALM,
    BUSY
  }

  /** An elicited answer, named only in {@link #ask}'s body. */
  public record Answer(
      Mood mood, @Schema(title = "Your name") String name, @Size(max = 8) String nickname) {}

  /**
   * A task with two steps: the first journals a {@code List<Receipt>} through a {@link TypeRef},
   * the second a {@link Receipt}. Neither type appears in the signature.
   */
  @ClewTask
  @ClewTool(description = "Tallies receipts, as a task")
  public String tally(
      @Schema(description = "How many receipts to tally") int count, ClewToolContext ctx) {
    List<Receipt> items =
        ctx.step(
            "items",
            new TypeRef<List<Receipt>>() {},
            () ->
                IntStream.rangeClosed(1, count)
                    .mapToObj(n -> new Receipt("R-" + n, n * 10))
                    .toList());
    Receipt total =
        ctx.step(
            "total",
            Receipt.class,
            () -> new Receipt("T-" + count, items.stream().mapToInt(Receipt::total).sum()));
    return "receipt %s total %d from %s"
        .formatted(
            total.id(),
            total.total(),
            items.stream().map(Receipt::id).collect(Collectors.joining(",")));
  }

  /** Elicits an {@link Answer} and echoes it. */
  @ClewTool(description = "Asks how the user is and echoes the answer")
  public String ask(ClewToolContext ctx) {
    Answer answer = ctx.elicit("answer", "How are you?", Answer.class).orElseThrow();
    return "mood %s name %s nickname %s".formatted(answer.mood(), answer.name(), answer.nickname());
  }

  /** Jakarta, Swagger and nullability keywords on plain parameters. */
  @ClewTool(description = "Checks in with a code and a label")
  public String checkIn(
      @Schema(description = "The code")
          @Pattern(regexp = "[a-z]+", flags = Pattern.Flag.CASE_INSENSITIVE)
          String code,
      @Schema(maxLength = 8, description = "The label") String label,
      @Schema(description = "The note") @Nullable String note) {
    return "checked in %s as %s (%s)".formatted(code, label, note);
  }

  /** Always fails; {@link SmokeErrors} translates the exception. */
  @ClewTool(description = "Always refuses")
  public String refuse() {
    throw new SmokeErrors.SmokeException("not today");
  }
}
