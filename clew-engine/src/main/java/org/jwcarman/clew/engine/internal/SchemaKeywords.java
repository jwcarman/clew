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

/**
 * The JSON Schema keywords and type names clew writes, named once. Internal; not part of clew's
 * API.
 */
public final class SchemaKeywords {

  /** {@code type}. */
  public static final String TYPE = "type";

  /** {@code title}. */
  public static final String TITLE = "title";

  /** {@code description}. */
  public static final String DESCRIPTION = "description";

  /** {@code default}. */
  public static final String DEFAULT = "default";

  /** {@code examples}. */
  public static final String EXAMPLES = "examples";

  /** {@code enum}. */
  public static final String ENUM = "enum";

  /** {@code format}. */
  public static final String FORMAT = "format";

  /** {@code pattern}. */
  public static final String PATTERN = "pattern";

  /** {@code minLength}. */
  public static final String MIN_LENGTH = "minLength";

  /** {@code maxLength}. */
  public static final String MAX_LENGTH = "maxLength";

  /** {@code minimum}. */
  public static final String MINIMUM = "minimum";

  /** {@code maximum}. */
  public static final String MAXIMUM = "maximum";

  /** {@code exclusiveMinimum}. */
  public static final String EXCLUSIVE_MINIMUM = "exclusiveMinimum";

  /** {@code exclusiveMaximum}. */
  public static final String EXCLUSIVE_MAXIMUM = "exclusiveMaximum";

  /** {@code multipleOf}. */
  public static final String MULTIPLE_OF = "multipleOf";

  /** {@code minItems}. */
  public static final String MIN_ITEMS = "minItems";

  /** {@code maxItems}. */
  public static final String MAX_ITEMS = "maxItems";

  /** {@code uniqueItems}. */
  public static final String UNIQUE_ITEMS = "uniqueItems";

  /** {@code items}. */
  public static final String ITEMS = "items";

  /** {@code properties}. */
  public static final String PROPERTIES = "properties";

  /** {@code const}. */
  public static final String CONST = "const";

  /** The {@code string} type. */
  public static final String STRING = "string";

  /** The {@code integer} type. */
  public static final String INTEGER = "integer";

  /** The {@code number} type. */
  public static final String NUMBER = "number";

  /** The {@code boolean} type. */
  public static final String BOOLEAN = "boolean";

  /** The {@code array} type. */
  public static final String ARRAY = "array";

  /** The {@code object} type. */
  public static final String OBJECT = "object";

  /** The {@code date-time} format. */
  public static final String DATE_TIME = "date-time";

  private SchemaKeywords() {}
}
