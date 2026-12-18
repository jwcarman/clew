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

import java.util.List;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.model.AudioContent;
import org.jwcarman.clew.model.CallToolResult;
import org.jwcarman.clew.model.EmbeddedResource;
import org.jwcarman.clew.model.ImageContent;
import org.jwcarman.clew.model.TextContent;
import org.jwcarman.clew.model.TextResourceContents;

/** The tools the conformance suite's tools scenarios call, by the names the suite expects. */
public class ConformanceTools {

  /** A 1x1 red PNG. */
  static final String RED_PIXEL_PNG =
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC";

  /** One millisecond of 8 kHz, 8-bit mono silence. */
  static final String SILENT_WAV =
      "UklGRiwAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQgAAACAgICAgICAgA==";

  /** The two ~50 ms waits between the scenario's three progress steps. */
  private static final long PROGRESS_RUN_MILLIS = 100;

  @ClewTool(name = "test_simple_text", description = "Returns simple text content")
  public String simpleText() {
    return "This is a simple text response for testing.";
  }

  @ClewTool(name = "test_image_content", description = "Returns image content")
  public ImageContent imageContent() {
    return new ImageContent(RED_PIXEL_PNG, "image/png", null, null);
  }

  @ClewTool(name = "test_audio_content", description = "Returns audio content")
  public AudioContent audioContent() {
    return new AudioContent(SILENT_WAV, "audio/wav", null, null);
  }

  @ClewTool(name = "test_embedded_resource", description = "Returns an embedded resource")
  public EmbeddedResource embeddedResource() {
    return new EmbeddedResource(
        new TextResourceContents(
            "test://embedded-resource",
            "text/plain",
            "This is an embedded resource content.",
            null),
        null,
        null);
  }

  @ClewTool(
      name = "test_multiple_content_types",
      description = "Returns text, image and resource content together")
  public CallToolResult multipleContentTypes() {
    return new CallToolResult(
        null,
        "complete",
        List.of(
            new TextContent("Multiple content types test:", null, null),
            new ImageContent(RED_PIXEL_PNG, "image/png", null, null),
            new EmbeddedResource(
                new TextResourceContents(
                    "test://mixed-content-resource",
                    "application/json",
                    "{\"test\":\"data\",\"value\":123}",
                    null),
                null,
                null)),
        null,
        null);
  }

  @ClewTool(name = "test_error_handling", description = "Always fails")
  public String errorHandling() {
    throw new ClewToolException("This tool intentionally returns an error for testing");
  }

  /**
   * Runs as long as the scenario expects. It does not report progress yet: tools get a progress API
   * in milestone 2, so {@code tools-call-with-progress} is an expected failure until then.
   */
  @ClewTool(name = "test_tool_with_progress", description = "Runs for about 100 ms")
  public String toolWithProgress() throws InterruptedException {
    Thread.sleep(PROGRESS_RUN_MILLIS);
    return "Progress tool completed";
  }
}
