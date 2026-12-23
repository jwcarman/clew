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
import java.util.Base64;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * The resources and the resource template the conformance suite's resources scenarios read, at the
 * URIs the suite expects.
 */
public class ConformanceResources {

  @ClewResource(
      uri = "test://static-text",
      name = "static-text",
      description = "A static text resource",
      mimeType = "text/plain")
  public String staticText() {
    return "This is the content of the static text resource.";
  }

  @ClewResource(
      uri = "test://static-binary",
      name = "static-binary",
      description = "A static binary resource: a 1x1 red PNG",
      mimeType = "image/png")
  public byte[] staticBinary() {
    return Base64.getDecoder().decode(ConformanceTools.RED_PIXEL_PNG);
  }

  @ClewResourceTemplate(
      uriTemplate = "test://template/{id}/data",
      name = "template-data",
      description = "A resource template that substitutes its id",
      mimeType = "application/json")
  public String templateData(@Schema(description = "The id") String id) {
    return JsonNodeFactory.instance
        .objectNode()
        .put("id", id)
        .put("templateTest", true)
        .put("data", "Data for ID: " + id)
        .toString();
  }
}
