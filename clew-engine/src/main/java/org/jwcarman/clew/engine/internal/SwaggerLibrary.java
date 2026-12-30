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
package org.jwcarman.clew.engine.internal;

import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import java.lang.reflect.AnnotatedElement;
import org.jwcarman.methodical.schema.AnnotationLibrary;
import org.jwcarman.methodical.schema.OpenApiAnnotations;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Swagger's annotations as methodical reads them, with the {@code example} of a property, which its
 * module leaves out, added.
 */
final class SwaggerLibrary implements AnnotationLibrary {

  private final OpenApiAnnotations annotations = new OpenApiAnnotations();
  private final ObjectMapper mapper;

  SwaggerLibrary(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  @Override
  public void register(SchemaGeneratorConfigBuilder config) {
    annotations.register(config);
    SwaggerExamples.register(config, mapper);
  }

  @Override
  public void apply(AnnotatedElement element, ObjectNode schema, ObjectMapper with) {
    annotations.apply(element, schema, with);
  }
}
