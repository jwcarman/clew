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
package org.jwcarman.clew.engine.handler;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewRequestContext;
import org.jwcarman.clew.engine.internal.SchemaAnnotations;
import org.jwcarman.specular.TypeRef;

/**
 * Everything clew knows about one handler method, whatever the primitive, derived once at startup;
 * the single source for its parameters, its result type and argument binding.
 *
 * <p>Every type is resolved against {@code beanClass}, so type variables bound by a subclass of a
 * generic base resolve. {@code resultType} is {@link #VOID} for {@code void} and {@code Void}
 * methods.
 */
public record HandlerMethod(
    Method method, Class<?> beanClass, List<HandlerParameter> parameters, TypeRef<?> resultType) {

  /** The result type of a handler that returns nothing ({@code void} or {@code Void}). */
  public static final TypeRef<Void> VOID = TypeRef.of(void.class);

  private static final String REACTIVE_STREAMS_PUBLISHER = "org.reactivestreams.Publisher";

  /** Creates a handler method, copying {@code parameters}. */
  public HandlerMethod {
    parameters = List.copyOf(parameters);
  }

  /** Returns whether the handler returns nothing. */
  public boolean returnsVoid() {
    return VOID.equals(resultType);
  }

  /**
   * Derives the handler model of {@code method} on {@code beanClass}, a handler of {@code kind};
   * {@code label} starts every startup error, such as {@code "Tool method"}.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}
   * @throws IllegalStateException if the method is not public or is static, if a parameter has no
   *     name or shares one with another, if a parameter or the result has a type clew cannot
   *     describe, if a parameter's {@code @Schema} tries to decide whether it is optional, if a
   *     parameter is a context type other than {@code kind}'s or wraps or extends one, or if the
   *     result is an {@code Optional}, a future or a reactive publisher
   */
  public static HandlerMethod of(
      Method method, Class<?> beanClass, String label, HandlerKind kind) {
    return of(method, beanClass, label, kind, AnnotationText.VERBATIM);
  }

  /**
   * As {@link #of(Method, Class, String, HandlerKind)}, resolving each parameter's {@code @Schema}
   * description with {@code text}.
   *
   * @throws IllegalStateException also if a description has a placeholder {@code text} cannot
   *     resolve
   */
  public static HandlerMethod of(
      Method method, Class<?> beanClass, String label, HandlerKind kind, AnnotationText text) {
    if (!method.getDeclaringClass().isAssignableFrom(beanClass)) {
      throw new IllegalArgumentException(
          "Method %s is not a method of %s".formatted(method, beanClass.getName()));
    }
    Subject subject = new Subject(label, method, beanClass);
    requireCallable(subject);
    Parameter[] declared = method.getParameters();
    List<HandlerParameter> parameters = new ArrayList<>(declared.length);
    Map<String, Integer> positions = new HashMap<>();
    for (int i = 0; i < declared.length; i++) {
      HandlerParameter parameter = parameter(declared[i], i, subject, kind, text);
      // A context parameter is not an argument, so its name cannot clash with one.
      Integer previous = parameter.isContext() ? null : positions.putIfAbsent(parameter.name(), i);
      if (previous != null) {
        throw new IllegalStateException(
            "%s has two parameters named '%s', at positions %d and %d"
                .formatted(subject, parameter.name(), previous, i));
      }
      parameters.add(parameter);
    }
    return new HandlerMethod(method, beanClass, parameters, resultType(subject));
  }

  /**
   * Names a handler method in a startup error, as {@code "<label> <class>.<method>"}, for example
   * {@code "Prompt method com.example.Prompts.greeting"}.
   */
  public static String describe(String label, Method method, Class<?> beanClass) {
    return "%s %s.%s".formatted(label, beanClass.getName(), method.getName());
  }

  /**
   * Why {@code type} cannot be a handler's result type, or empty if it can: a type variable that
   * cannot be resolved, a bare wildcard, an {@code Optional}, a future or a reactive publisher.
   *
   * @param type the declared result type, or a type a result wraps
   * @return the problem, phrased as the end of a sentence, or empty
   */
  public static Optional<String> resultTypeProblem(TypeRef<?> type) {
    if (!type.unresolvedVariables().isEmpty()) {
      return Optional.of(
          "its type variables " + type.unresolvedVariables() + " cannot be resolved");
    }
    if (type.isWildcard()) {
      return Optional.of("a bare wildcard type is not a concrete result type; name the type");
    }
    Class<?> erasure = type.erasure();
    if (erasure == Optional.class) {
      return Optional.of("return the value instead of an Optional");
    }
    if (Future.class.isAssignableFrom(erasure) || CompletionStage.class.isAssignableFrom(erasure)) {
      return Optional.of(
          "return the value directly instead of a future; handlers run on their own virtual"
              + " thread and may block");
    }
    if (Flow.Publisher.class.isAssignableFrom(erasure) || isReactiveStreamsPublisher(erasure)) {
      return Optional.of("reactive publishers are not supported; return the value directly");
    }
    return Optional.empty();
  }

  /**
   * A handler method must be a public instance method: clew calls it on the bean (through any
   * proxy, so advice applies), and a proxy only intercepts public instance methods.
   */
  private static void requireCallable(Subject subject) {
    int modifiers = subject.method().getModifiers();
    if (!Modifier.isPublic(modifiers)) {
      throw new IllegalStateException("%s must be public".formatted(subject));
    }
    if (Modifier.isStatic(modifiers)) {
      throw new IllegalStateException("%s must not be static".formatted(subject));
    }
  }

  /**
   * The one place a parameter's name, type and {@code required} flag are decided. The Java type
   * alone decides {@code required}: an {@code Optional} of any kind or a non-primitive with a known
   * {@code @Nullable} is optional, and a {@code @Schema} attribute that says otherwise is refused.
   */
  private static HandlerParameter parameter(
      Parameter parameter, int position, Subject subject, HandlerKind kind, AnnotationText text) {
    TypeRef<?> type = TypeRef.parameterType(parameter, subject.beanClass());
    if (!type.unresolvedVariables().isEmpty()) {
      throw new IllegalStateException(
          "%s has parameter '%s' of type %s, whose type variables %s cannot be resolved against %s"
              .formatted(
                  subject,
                  parameter.getName(),
                  type.type().getTypeName(),
                  type.unresolvedVariables(),
                  subject.beanClass().getName()));
    }
    ClewParam clewParam = parameter.getAnnotation(ClewParam.class);
    HandlerParameter context = new HandlerParameter(parameter.getName(), type, false, null, null);
    if (context.isContext()) {
      return requireOwnContext(context, clewParam, position, subject, kind);
    }
    Optional<Class<?>> wrapped = contextIn(type.type(), new HashSet<>());
    if (wrapped.isPresent()) {
      throw new IllegalStateException(
          "%s: parameter %d has type %s, which wraps or implements %s; declare a plain %s parameter"
              .formatted(
                  subject,
                  position,
                  type.type().getTypeName(),
                  wrapped.get().getSimpleName(),
                  kind.contextType().getSimpleName()));
    }
    if (parameter.getType().isPrimitive() && Nullability.carriesNullable(parameter)) {
      throw new IllegalStateException(
          ("%s: parameter '%s' is a primitive but carries @Nullable; a primitive can never be"
                  + " null, so remove the annotation or use the boxed type")
              .formatted(subject, parameter.getName()));
    }
    String name = parameterName(parameter, position, clewParam, subject);
    SchemaAnnotations.optionality(parameter)
        .ifPresent(attribute -> {
          throw new IllegalStateException(
              "%s: %s"
                  .formatted(
                      subject,
                      SchemaAnnotations.refusal("parameter '%s'".formatted(name), attribute)));
        });
    // An Optional of any kind or a non-primitive @Nullable may be left out or sent as null.
    boolean optional = Nullability.isNullable(parameter);
    return new HandlerParameter(
        name,
        type,
        !optional,
        emptyToNull(
            AnnotationText.resolve(
                text,
                subject.toString(),
                "@Schema description of parameter '%s'".formatted(name),
                SchemaAnnotations.description(parameter))),
        clewParam == null ? null : emptyToNull(clewParam.header()));
  }

  /**
   * The request's context, not an argument: it needs no name, is never required and has no
   * description. Its name may be arg0, so errors name its position. Only the context type of the
   * handler's own kind is accepted.
   */
  private static HandlerParameter requireOwnContext(
      HandlerParameter context,
      ClewParam clewParam,
      int position,
      Subject subject,
      HandlerKind kind) {
    Class<?> declared = context.type().erasure();
    if (declared != kind.contextType()) {
      throw new IllegalStateException(
          "%s: parameter %d is a %s; a %s takes a %s"
              .formatted(
                  subject,
                  position,
                  declared.getSimpleName(),
                  kind.noun(),
                  kind.contextType().getSimpleName()));
    }
    if (clewParam != null) {
      throw new IllegalStateException(
          "%s: parameter %d is a %s and must not carry @ClewParam"
              .formatted(subject, position, declared.getSimpleName()));
    }
    return context;
  }

  /**
   * The context type {@code type} is, implements or contains anywhere in its structure (type
   * arguments, wildcard bounds, array components and record components), or empty. A type that
   * implements several is reported as the most specific.
   */
  private static Optional<Class<?>> contextIn(Type type, Set<Class<?>> visited) {
    return switch (type) {
      case Class<?> c -> contextInClass(c, visited);
      case ParameterizedType p ->
          contextIn(p.getRawType(), visited)
              .or(() -> firstContext(p.getActualTypeArguments(), visited));
      case GenericArrayType a -> contextIn(a.getGenericComponentType(), visited);
      case WildcardType w ->
          firstContext(w.getUpperBounds(), visited)
              .or(() -> firstContext(w.getLowerBounds(), visited));
      default -> Optional.empty();
    };
  }

  private static Optional<Class<?>> contextInClass(Class<?> type, Set<Class<?>> visited) {
    if (ClewRequestContext.class.isAssignableFrom(type)) {
      for (Class<?> context : HandlerKind.CONTEXT_TYPES) {
        if (context.isAssignableFrom(type)) {
          return Optional.of(context);
        }
      }
    }
    if (type.isArray()) {
      return contextIn(type.getComponentType(), visited);
    }
    // A record is bound from its components, so a context inside one is as wrong as a wrapped one.
    // A record that refers to itself is looked at once.
    if (type.isRecord() && visited.add(type)) {
      return firstContext(
          Arrays.stream(type.getRecordComponents())
              .map(RecordComponent::getGenericType)
              .toArray(Type[]::new),
          visited);
    }
    return Optional.empty();
  }

  private static Optional<Class<?>> firstContext(Type[] types, Set<Class<?>> visited) {
    for (Type type : types) {
      Optional<Class<?>> found = contextIn(type, visited);
      if (found.isPresent()) {
        return found;
      }
    }
    return Optional.empty();
  }

  private static String parameterName(
      Parameter parameter, int position, ClewParam clewParam, Subject subject) {
    if (clewParam != null && !clewParam.name().isEmpty()) {
      return clewParam.name();
    }
    if (!parameter.isNamePresent()) {
      throw new IllegalStateException(
          "%s: parameter %d has no name; compile with -parameters or set @ClewParam(name = ...)"
              .formatted(subject, position));
    }
    return parameter.getName();
  }

  private static TypeRef<?> resultType(Subject subject) {
    TypeRef<?> type = TypeRef.returnType(subject.method(), subject.beanClass());
    Class<?> erasure = type.erasure();
    if (erasure == void.class || erasure == Void.class) {
      return VOID;
    }
    resultTypeProblem(type)
        .ifPresent(problem -> {
          throw new IllegalStateException(
              "%s returns %s, which is not supported: %s"
                  .formatted(subject, type.type().getTypeName(), problem));
        });
    return type;
  }

  /** Matches by name so clew needs no Reactive Streams dependency. */
  private static boolean isReactiveStreamsPublisher(Class<?> type) {
    if (type == null) {
      return false;
    }
    if (type.getName().equals(REACTIVE_STREAMS_PUBLISHER)) {
      return true;
    }
    return isReactiveStreamsPublisher(type.getSuperclass())
        || Arrays.stream(type.getInterfaces()).anyMatch(HandlerMethod::isReactiveStreamsPublisher);
  }

  private static String emptyToNull(String value) {
    return value.isEmpty() ? null : value;
  }

  /** The method a startup error is about, written as {@code "<label> <class>.<method>"}. */
  private record Subject(String label, Method method, Class<?> beanClass) {
    @Override
    public String toString() {
      return describe(label, method, beanClass);
    }
  }
}
