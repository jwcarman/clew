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

package org.jwcarman.clew.conformance;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.model.content.AudioContent;
import org.jwcarman.clew.model.content.EmbeddedResource;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.tool.CallToolResult;

/** The tools the conformance suite's tools scenarios call, by the names the suite expects. */
public class ConformanceTools {

  /** A 1x1 red PNG. */
  static final String RED_PIXEL_PNG =
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC";

  /** One millisecond of 8 kHz, 8-bit mono silence. */
  static final String SILENT_WAV =
      "UklGRiwAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQgAAACAgICAgICAgA==";

  /** The scenario's wait between two progress steps. */
  private static final long PROGRESS_STEP_MILLIS = 50;

  /** The scenario's total, which its three steps reach. */
  private static final double PROGRESS_TOTAL = 100;

  @ClewTool(name = "test_simple_text", description = "Returns simple text content")
  public String simpleText() {
    return "This is a simple text response for testing.";
  }

  @ClewTool(name = "test_image_content", description = "Returns image content")
  public ImageContent imageContent() {
    return ImageContent.of(RED_PIXEL_PNG, "image/png");
  }

  @ClewTool(name = "test_audio_content", description = "Returns audio content")
  public AudioContent audioContent() {
    return AudioContent.of(SILENT_WAV, "audio/wav");
  }

  @ClewTool(name = "test_embedded_resource", description = "Returns an embedded resource")
  public EmbeddedResource embeddedResource() {
    return EmbeddedResource.of(
        TextResourceContents.of("test://embedded-resource", "This is an embedded resource content.")
            .withMimeType("text/plain"));
  }

  @ClewTool(
      name = "test_multiple_content_types",
      description = "Returns text, image and resource content together")
  public CallToolResult multipleContentTypes() {
    return CallToolResult.of(
        TextContent.of("Multiple content types test:"),
        ImageContent.of(RED_PIXEL_PNG, "image/png"),
        EmbeddedResource.of(
            TextResourceContents.of(
                    "test://mixed-content-resource", "{\"test\":\"data\",\"value\":123}")
                .withMimeType("application/json")));
  }

  /**
   * Mirrors its {@code region} argument into the {@code Mcp-Param-Region} header, for the draft
   * suite's {@code http-custom-header-server-validation} scenario (SEP-2243).
   */
  @ClewTool(name = "test_header_param", description = "Routes to a region named in a header")
  public String headerParam(
      @Schema(description = "The region to route to") @ClewParam(header = "Region") String region) {
    return "Routed to " + region;
  }

  @ClewTool(name = "test_error_handling", description = "Always fails")
  public String errorHandling() {
    throw new ClewToolException("This tool intentionally returns an error for testing");
  }

  /**
   * Reports 0/100, 50/100 and 100/100 with about 50 ms between them, as the scenario asks. Without
   * a {@code progressToken} in the request, {@code progress} does nothing and the tool just waits.
   */
  @ClewTool(name = "test_tool_with_progress", description = "Reports progress in three steps")
  public String toolWithProgress(ClewToolContext ctx) throws InterruptedException {
    ctx.progress(Progress.of(0).withTotal(PROGRESS_TOTAL));
    Thread.sleep(PROGRESS_STEP_MILLIS);
    ctx.progress(Progress.of(50).withTotal(PROGRESS_TOTAL));
    Thread.sleep(PROGRESS_STEP_MILLIS);
    ctx.progress(Progress.of(100).withTotal(PROGRESS_TOTAL));
    return "Progress tool completed";
  }
}
