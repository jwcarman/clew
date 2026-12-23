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
import java.util.List;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.model.Role;
import org.jwcarman.clew.model.content.EmbeddedResource;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.prompt.PromptMessage;
import org.jwcarman.clew.model.resource.TextResourceContents;

/** The prompts the conformance suite's prompts scenarios get, by the names the suite expects. */
public class ConformancePrompts {

  @ClewPrompt(name = "test_simple_prompt", description = "A simple prompt without arguments")
  public String simplePrompt() {
    return "This is a simple prompt for testing.";
  }

  @ClewPrompt(
      name = "test_prompt_with_arguments",
      description = "A prompt that substitutes its two arguments")
  public String promptWithArguments(
      @Schema(description = "First test argument") String arg1,
      @Schema(description = "Second test argument") String arg2) {
    return "Prompt with arguments: arg1='%s', arg2='%s'".formatted(arg1, arg2);
  }

  @ClewPrompt(
      name = "test_prompt_with_embedded_resource",
      description = "A prompt that embeds a resource")
  public List<PromptMessage> promptWithEmbeddedResource(
      @Schema(description = "URI of the resource to embed") String resourceUri) {
    return List.of(
        PromptMessage.of(
            Role.USER,
            EmbeddedResource.of(
                TextResourceContents.of(resourceUri, "Embedded resource content for testing.")
                    .withMimeType("text/plain"))),
        PromptMessage.of(Role.USER, TextContent.of("Please process the embedded resource above.")));
  }

  @ClewPrompt(name = "test_prompt_with_image", description = "A prompt that shows an image")
  public List<PromptMessage> promptWithImage() {
    return List.of(
        PromptMessage.of(Role.USER, ImageContent.of(ConformanceTools.RED_PIXEL_PNG, "image/png")),
        PromptMessage.of(Role.USER, TextContent.of("Please analyze the image above.")));
  }
}
