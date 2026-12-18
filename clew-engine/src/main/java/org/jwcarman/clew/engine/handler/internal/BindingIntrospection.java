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
package org.jwcarman.clew.engine.handler.internal;

import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.introspect.ClassIntrospector;

/**
 * The binding mapper's own bean introspection of a user type: the properties it names and which
 * exist, after its naming strategy, {@code @JsonProperty}, {@code @JsonIgnore}, mixins and modules.
 * Tool schemas and elicitation schemas both read names from here, so a schema names what binding
 * accepts.
 */
public final class BindingIntrospection {

  private BindingIntrospection() {}

  /** {@code type} as {@code binding} introspects it for writing. */
  public static BeanDescription forSerialization(ObjectMapper binding, Class<?> type) {
    ClassIntrospector introspector = binding.serializationConfig().classIntrospectorInstance();
    JavaType javaType = binding.getTypeFactory().constructType(type);
    return introspector.introspectForSerialization(
        javaType, introspector.introspectClassAnnotations(javaType));
  }

  /**
   * {@code type} as {@code binding} introspects it for reading; a record's creator properties are
   * the parameters of the constructor the mapper builds it through.
   */
  public static BeanDescription forDeserialization(ObjectMapper binding, Class<?> type) {
    ClassIntrospector introspector = binding.deserializationConfig().classIntrospectorInstance();
    JavaType javaType = binding.getTypeFactory().constructType(type);
    return introspector.introspectForDeserialization(
        javaType, introspector.introspectClassAnnotations(javaType));
  }
}
