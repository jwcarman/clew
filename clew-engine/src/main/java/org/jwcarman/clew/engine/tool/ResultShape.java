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

import java.nio.file.Path;
import java.util.Collection;
import java.util.Iterator;
import java.util.Optional;
import java.util.stream.BaseStream;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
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
    /**
     * A content block, or a collection, array, stream, iterator or other iterable of them: the
     * result's content.
     */
    CONTENT,
    /** A {@code CallToolResult}: sent as the tool built it. */
    RESULT,
    /** Structured content with no generated schema ({@code Object}, {@code JsonNode}). */
    UNTYPED,
    /**
     * Structured content described by {@link #described}: the declared type, or a list of the
     * elements for a type whose values are drained into one (see {@link #isDrained}).
     */
    STRUCTURED
  }

  private static final TypeRef<Object> OBJECT = TypeRef.of(Object.class);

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
    if (isDrained(erasure)) {
      TypeRef<?> element = elementType(type).map(ResultShape::bound).orElse(OBJECT);
      return new ResultShape(Kind.STRUCTURED, TypeRef.listOf(element));
    }
    return new ResultShape(Kind.STRUCTURED, type);
  }

  /**
   * Whether a value of {@code type} is drained into a list before it is mapped: a stream (a
   * primitive one too), an iterator, or an iterable that is not a collection, except a {@code Path}
   * (an iterable of its names, which the mapper writes as one string) and a {@code JsonNode}.
   */
  static boolean isDrained(Class<?> type) {
    return BaseStream.class.isAssignableFrom(type)
        || Iterator.class.isAssignableFrom(type)
        || (Iterable.class.isAssignableFrom(type)
            && !Collection.class.isAssignableFrom(type)
            && !Path.class.isAssignableFrom(type)
            && !JsonNode.class.isAssignableFrom(type));
  }

  /**
   * Whether {@code type} is a collection, array, stream, iterator or other iterable whose elements
   * are content blocks.
   */
  static boolean isContentBlocks(TypeRef<?> type) {
    return elementType(type)
        .map(element -> ContentBlock.class.isAssignableFrom(bound(element).erasure()))
        .orElse(false);
  }

  /**
   * The element type of a collection, array, stream, iterator or other iterable type ({@code
   * Integer} for an {@code IntStream}, and so on), or empty for any other type.
   */
  private static Optional<TypeRef<?>> elementType(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    if (type.isArray()) {
      return type.componentType();
    }
    if (Collection.class.isAssignableFrom(erasure)) {
      return type.typeArgument(Collection.class, 0);
    }
    if (!isDrained(erasure)) {
      return Optional.empty();
    }
    if (IntStream.class.isAssignableFrom(erasure)) {
      return Optional.of(TypeRef.of(Integer.class));
    }
    if (LongStream.class.isAssignableFrom(erasure)) {
      return Optional.of(TypeRef.of(Long.class));
    }
    if (DoubleStream.class.isAssignableFrom(erasure)) {
      return Optional.of(TypeRef.of(Double.class));
    }
    if (BaseStream.class.isAssignableFrom(erasure)) {
      return type.typeArgument(BaseStream.class, 0);
    }
    if (Iterator.class.isAssignableFrom(erasure)) {
      return type.typeArgument(Iterator.class, 0);
    }
    return type.typeArgument(Iterable.class, 0);
  }

  /** A wildcard's upper bound ({@code Object} for {@code ?}); any other type itself. */
  private static TypeRef<?> bound(TypeRef<?> type) {
    if (!type.isWildcard()) {
      return type;
    }
    return type.upperBounds().stream().findFirst().orElse(OBJECT);
  }
}
