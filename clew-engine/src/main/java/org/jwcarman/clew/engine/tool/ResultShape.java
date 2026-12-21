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

package org.jwcarman.clew.engine.tool;

import java.util.Collection;
import java.util.Optional;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.JsonNode;

/**
 * What a tool's declared result type sends, decided once at startup from the type alone.
 *
 * @param kind what the result becomes on the wire
 * @param described the type the output schema describes, for {@link Kind#STRUCTURED}; else null
 */
record ResultShape(Kind kind, TypeRef<?> described) {

  /** What a declared result type becomes on the wire. */
  enum Kind {
    /** {@code void}: empty content. */
    NOTHING,
    /** A {@code CharSequence}: one text block. */
    TEXT,
    /** A content block, or a collection or array of them: the result's content. */
    CONTENT,
    /** A {@code CallToolResult}: sent as the tool built it. */
    RESULT,
    /** Structured content with no generated schema ({@code Object}, {@code JsonNode}). */
    UNTYPED,
    /** Structured content described by {@link #described}. */
    STRUCTURED
  }

  private static final ResultShape NOTHING = new ResultShape(Kind.NOTHING, null);
  private static final ResultShape TEXT = new ResultShape(Kind.TEXT, null);
  private static final ResultShape CONTENT = new ResultShape(Kind.CONTENT, null);
  private static final ResultShape RESULT = new ResultShape(Kind.RESULT, null);
  private static final ResultShape UNTYPED = new ResultShape(Kind.UNTYPED, null);

  /** Whether a result of this shape can carry {@code structuredContent}. */
  boolean structured() {
    return kind == Kind.RESULT || kind == Kind.UNTYPED || kind == Kind.STRUCTURED;
  }

  /** The shape of the result {@code sig}'s method declares. */
  static ResultShape of(ToolSignature sig) {
    return of(sig.handler().resultType());
  }

  /** The shape of a result declared as {@code type}. */
  static ResultShape of(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    if (erasure == void.class || erasure == Void.class) {
      return NOTHING;
    }
    if (CharSequence.class.isAssignableFrom(erasure)) {
      return TEXT;
    }
    if (ContentBlock.class.isAssignableFrom(erasure) || isContentBlocks(type)) {
      return CONTENT;
    }
    if (CallToolResult.class.isAssignableFrom(erasure)) {
      return RESULT;
    }
    if (erasure == Object.class || JsonNode.class.isAssignableFrom(erasure)) {
      return UNTYPED;
    }
    return new ResultShape(Kind.STRUCTURED, type);
  }

  /** Whether {@code type} is a collection or array whose elements are content blocks. */
  static boolean isContentBlocks(TypeRef<?> type) {
    return elementType(type)
        .map(element -> ContentBlock.class.isAssignableFrom(bound(element).erasure()))
        .orElse(false);
  }

  /** The element type of a collection or array type, or empty for any other type. */
  private static Optional<TypeRef<?>> elementType(TypeRef<?> type) {
    if (type.isArray()) {
      return type.componentType();
    }
    if (Collection.class.isAssignableFrom(type.erasure())) {
      return type.typeArgument(Collection.class, 0);
    }
    return Optional.empty();
  }

  /** A wildcard's upper bound ({@code Object} for {@code ?}); any other type itself. */
  private static TypeRef<?> bound(TypeRef<?> type) {
    if (!type.isWildcard()) {
      return type;
    }
    return type.upperBounds().stream().findFirst().orElse(TypeRef.of(Object.class));
  }
}
