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

import com.github.victools.jsonschema.generator.CustomDefinition;
import com.github.victools.jsonschema.generator.CustomPropertyDefinition;
import com.github.victools.jsonschema.generator.FieldScope;
import com.github.victools.jsonschema.generator.MemberScope;
import com.github.victools.jsonschema.generator.SchemaGenerationContext;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import com.github.victools.jsonschema.module.jakarta.validation.JakartaValidationModule;
import com.github.victools.jsonschema.module.jakarta.validation.JakartaValidationOption;
import jakarta.validation.Constraint;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import java.lang.annotation.Annotation;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jwcarman.clew.engine.internal.TypeArgumentConstraints.Place;
import tools.jackson.databind.node.ObjectNode;

/**
 * The victools Jakarta Validation module, with {@code @Pattern} and {@code @Email(regexp)} anchored
 * as {@link JakartaPatterns} does for a tool parameter, so both keep Jakarta's whole-value meaning.
 * Constraints on type arguments count at any depth, as {@link TypeArgumentConstraints} has it.
 * Loaded only when the Jakarta Validation jar is on the class path.
 */
final class AnchoredJakartaModule extends JakartaValidationModule {

  /** The default of {@code @Email(regexp)}: any value, so no pattern. */
  static final String ANY = ".*";

  AnchoredJakartaModule() {
    super(JakartaValidationOption.INCLUDE_PATTERN_EXPRESSIONS);
  }

  @Override
  public void applyToConfigBuilder(SchemaGeneratorConfigBuilder builder) {
    super.applyToConfigBuilder(builder);
    builder.forFields().withCustomDefinitionProvider(AnchoredJakartaModule::nested);
    builder.forFields().withInstanceAttributeOverride(AnchoredJakartaModule::constrainKeys);
  }

  /**
   * Finds the annotation on the value the scope stands for. The module's own lookup takes the first
   * type argument of the declared type for any container item, so it would give the strings of an
   * {@code Optional<@Size(max = 4) List<String>>} the list's constraint.
   */
  @Override
  protected <A extends Annotation> A getAnnotationFromFieldOrGetter(
      MemberScope<?, ?> member, Class<A> type, Function<A, Class<?>[]> groups) {
    if (!(member instanceof FieldScope field)) {
      return super.getAnnotationFromFieldOrGetter(member, type, groups);
    }
    Predicate<Annotation> composed =
        annotation -> annotation.annotationType().isAnnotationPresent(Constraint.class);
    for (Place place : TypeArgumentConstraints.places(field)) {
      A found = field.getContext().getAnnotationFromList(type, place.annotations(), composed);
      if (found != null) {
        return found;
      }
    }
    return field.getAnnotationConsideringFieldAndGetterIfSupported(type, composed);
  }

  /**
   * The definition of a container's item whose own type arguments are constrained, which the
   * generator would describe by its type alone; null leaves the scope to the generator. A
   * constraint with no place in the field's schema is refused here.
   */
  private static CustomPropertyDefinition nested(
      FieldScope field, SchemaGenerationContext context) {
    TypeArgumentConstraints constraints =
        new TypeArgumentConstraints(context::createDefinitionReference, where(field));
    for (Place place : TypeArgumentConstraints.places(field)) {
      if (TypeArgumentConstraints.inside(place.type())) {
        if (field.isFakeContainerItemScope()) {
          return new CustomPropertyDefinition(
              constraints.describe(place.type(), place.resolved(), place.declared()),
              CustomDefinition.AttributeInclusion.YES);
        }
        constraints.requirePlaces(place.type(), place.resolved(), place.declared());
      }
    }
    return null;
  }

  /** Writes the constraints on a map field's keys; those of a map inside another are nested. */
  private static void constrainKeys(
      ObjectNode attributes, FieldScope field, SchemaGenerationContext context) {
    if (field.isFakeContainerItemScope()) {
      return;
    }
    for (Place place : TypeArgumentConstraints.places(field)) {
      if (place.resolved().isInstanceOf(Map.class)) {
        TypeArgumentConstraints.propertyNames(place.type(), where(field))
            .ifPresent(names -> attributes.set(TypeArgumentConstraints.PROPERTY_NAMES, names));
      }
    }
  }

  private static String where(FieldScope field) {
    Class<?> owner = field.getDeclaringType().getErasedType();
    return "%s %s of %s %s"
        .formatted(
            owner.isRecord() ? "component" : "field",
            field.getDeclaredName(),
            owner.isRecord() ? "record" : "class",
            owner.getSimpleName());
  }

  @Override
  protected String resolveStringPattern(MemberScope<?, ?> member) {
    if (!member.getType().isInstanceOf(CharSequence.class)) {
      return null;
    }
    String where = member.getDeclaringType().getErasedType().getName() + "." + member.getName();
    Pattern pattern = getAnnotationFromFieldOrGetter(member, Pattern.class, Pattern::groups);
    if (pattern != null) {
      return JakartaPatterns.anchored(pattern.regexp(), pattern.flags(), where);
    }
    Email email = getAnnotationFromFieldOrGetter(member, Email.class, Email::groups);
    if (email != null && !ANY.equals(email.regexp())) {
      return JakartaPatterns.anchored(email.regexp(), email.flags(), where);
    }
    return null;
  }
}
