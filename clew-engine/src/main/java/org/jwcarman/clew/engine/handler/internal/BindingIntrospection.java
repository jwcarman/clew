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

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import tools.jackson.databind.AnnotationIntrospector;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.introspect.ClassIntrospector;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.bean.BeanSerializerBase;

/**
 * The binding mapper's own bean introspection of a user type: the properties it names and which
 * exist, after its naming strategy, {@code @JsonProperty}, {@code @JsonIgnore}, mixins and modules.
 * Tool schemas and elicitation schemas both read names from here, so a schema names what binding
 * accepts.
 *
 * <p>Some ways of dropping a property leave it among the introspected properties and are applied
 * later, when the mapper builds its (de)serializer: class-level {@code @JsonIgnoreProperties},
 * {@code @JsonIncludeProperties} and config-override ignorals, from the class or a mixin. {@link
 * #droppedOnRead} and {@link #droppedOnWrite} apply them as the mapper does.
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

  /**
   * The record components of {@code type} that no creator parameter of {@code binding} supplies, by
   * name, in component order: as when a {@code @JsonCreator} factory takes fewer parameters than
   * the record has components. The parameter's type is not compared. A component the mapper ignores
   * when reading is not one: it is never supplied, and binding leaves it empty.
   */
  public static List<String> outsideCanonicalConstructor(ObjectMapper binding, Class<?> type) {
    Map<String, BeanPropertyDefinition> creator = creatorProperties(binding, type);
    Set<String> dropped = droppedOnRead(binding, type);
    List<String> outside = new ArrayList<>();
    for (RecordComponent component : type.getRecordComponents()) {
      String name = component.getName();
      if (!dropped.contains(name) && !creator.containsKey(name)) {
        outside.add(name);
      }
    }
    return List.copyOf(outside);
  }

  /**
   * Requires {@code binding} to supply every component of the record {@code type} by name from a
   * creator parameter, as it does through the canonical constructor. A creator that leaves a
   * component out would build the record with a value the client never sent.
   *
   * @param subject what takes the record, to start the message with
   * @throws IllegalStateException if a component is left out
   */
  public static void requireEveryComponent(ObjectMapper binding, Class<?> type, String subject) {
    List<String> outside = outsideCanonicalConstructor(binding, type);
    if (!outside.isEmpty()) {
      throw new IllegalStateException(
          ("%s is the record %s, but its creator does not take %s; remove the extra creator, or"
                  + " make it take every component")
              .formatted(subject, type.getName(), String.join(", ", outside)));
    }
  }

  /**
   * The components of the record {@code type}, by name, that {@code binding} writes and then reads
   * back from what it wrote: neither side drops them, a creator parameter takes them, and the name
   * they are written with is one they are read by, an alias included.
   */
  public static Set<String> writtenAndReadBack(ObjectMapper binding, Class<?> type) {
    Set<String> droppedOnWrite = droppedOnWrite(binding, type);
    Set<String> droppedOnRead = droppedOnRead(binding, type);
    Map<String, BeanPropertyDefinition> creator = creatorProperties(binding, type);
    Set<String> kept = new HashSet<>();
    for (BeanPropertyDefinition written : forSerialization(binding, type).findProperties()) {
      String component = written.getInternalName();
      BeanPropertyDefinition read = creator.get(component);
      if (written.couldSerialize()
          && !droppedOnWrite.contains(component)
          && read != null
          && !droppedOnRead.contains(component)
          && readsName(read, written.getName())) {
        kept.add(component);
      }
    }
    return Set.copyOf(kept);
  }

  /**
   * The components of the record {@code type} that {@code binding} {@linkplain #writtenAndReadBack
   * writes and reads back} as a member of the root whatever their value, inclusion rules aside:
   * each as the names it is read by, its written name among them.
   *
   * <p>In doubt a component is left out. It counts only if the serializer the mapper uses writes it
   * with a plain property writer, which an unwrapped or any-getter component does not have, nor
   * does any component of a type with a serializer of its own. None counts when a property filter
   * or a root wrapper applies, or when a module puts in property writers of its own.
   *
   * <p>The serializer comes from {@code _serializationContext()}, a public method that Jackson
   * means for internal use; a Jackson upgrade may change it.
   */
  public static List<Set<String>> alwaysWritten(ObjectMapper binding, Class<?> type) {
    if (binding.serializationConfig().isEnabled(SerializationFeature.WRAP_ROOT_VALUE)
        || writtenItsOwnWay(binding, type)) {
      return List.of();
    }
    Set<String> written = new HashSet<>();
    binding
        ._serializationContext()
        .findRootValueSerializer(type)
        .properties()
        .forEachRemaining(writer -> {
          if (writer.getClass() == BeanPropertyWriter.class) {
            written.add(writer.getName());
          }
        });
    Set<String> kept = writtenAndReadBack(binding, type);
    return creatorProperties(binding, type).values().stream()
        .filter(read -> kept.contains(read.getInternalName()))
        .map(BindingIntrospection::readNames)
        .filter(names -> names.stream().anyMatch(written::contains))
        .toList();
  }

  /**
   * The primitive components of the record {@code type} that {@code binding} reads, each as the
   * names it is read by.
   */
  public static List<Set<String>> primitivesRead(ObjectMapper binding, Class<?> type) {
    Set<String> dropped = droppedOnRead(binding, type);
    return creatorProperties(binding, type).values().stream()
        .filter(read -> read.getRawPrimaryType().isPrimitive())
        .filter(read -> !dropped.contains(read.getInternalName()))
        .map(BindingIntrospection::readNames)
        .toList();
  }

  /**
   * Whether {@code binding} writes {@code type} with a serializer of its own or through a property
   * filter: either may leave out a property that the introspection of the type says is written.
   */
  public static boolean writtenItsOwnWay(ObjectMapper binding, Class<?> type) {
    SerializationConfig config = binding.serializationConfig();
    return !(binding._serializationContext().findRootValueSerializer(type)
            instanceof BeanSerializerBase)
        || config
                .getAnnotationIntrospector()
                .findFilterId(config, forSerialization(binding, type).getClassInfo())
            != null;
  }

  /** Whether {@code binding} writes {@code type}'s properties as an array, without their names. */
  public static boolean writtenAsArray(ObjectMapper binding, Class<?> type) {
    return forSerialization(binding, type).supplier().findExpectedFormat(type).getShape()
        == JsonFormat.Shape.ARRAY;
  }

  /**
   * The component of the record {@code type} whose creator parameter is a {@code @JsonAnySetter},
   * which {@code binding} fills with the properties that have no parameter of their own. A
   * {@code @JsonAnySetter} method does not count: a record has nowhere to keep what it is given.
   */
  public static Optional<String> collectorOfOtherNames(ObjectMapper binding, Class<?> type) {
    DeserializationConfig config = binding.deserializationConfig();
    AnnotationIntrospector annotations = config.getAnnotationIntrospector();
    return creatorProperties(binding, type).values().stream()
        .filter(property ->
            Boolean.TRUE.equals(
                annotations.hasAnySetter(config, property.getConstructorParameter())))
        .map(BeanPropertyDefinition::getInternalName)
        .findFirst();
  }

  private static boolean readsName(BeanPropertyDefinition read, String name) {
    return readNames(read).contains(name);
  }

  /** The names a property is read by: its own and its aliases. */
  private static Set<String> readNames(BeanPropertyDefinition read) {
    Set<String> names = new HashSet<>();
    names.add(read.getName());
    read.findAliases().forEach(alias -> names.add(alias.getSimpleName()));
    return names;
  }

  /** The creator properties of {@code type} as {@code binding} reads it, by internal name. */
  public static Map<String, BeanPropertyDefinition> creatorProperties(
      ObjectMapper binding, Class<?> type) {
    Map<String, BeanPropertyDefinition> creator = new HashMap<>();
    for (BeanPropertyDefinition definition : forDeserialization(binding, type).findProperties()) {
      if (definition.hasConstructorParameter()) {
        creator.put(definition.getInternalName(), definition);
      }
    }
    return creator;
  }

  /** Whether {@code creator} has a parameter for {@code component}, of the component's type. */
  public static boolean builtFrom(
      Map<String, BeanPropertyDefinition> creator, RecordComponent component) {
    BeanPropertyDefinition definition = creator.get(component.getName());
    return definition != null && definition.getRawPrimaryType() == component.getType();
  }

  /**
   * The internal names (field and record component names) of {@code type}'s properties that {@code
   * binding} drops when it reads JSON: ignored ({@code @JsonIgnore}, read-only access), named by a
   * class-level or config-override ignoral that applies to reading, or left out by an inclusion
   * list. A field whose getter and setter carry different names is dropped when its read name is:
   * the getter's name alone cannot bind it.
   */
  public static Set<String> droppedOnRead(ObjectMapper binding, Class<?> type) {
    BeanDescription description = forDeserialization(binding, type);
    JsonIgnoreProperties.Value ignorals =
        binding
            .deserializationConfig()
            .getDefaultPropertyIgnorals(type, description.getClassInfo());
    return dropped(
        binding.deserializationConfig(),
        type,
        description,
        ignorals.findIgnoredForDeserialization(),
        BeanPropertyDefinition::couldDeserialize,
        Unusable.ABSTAINS);
  }

  /**
   * The internal names of {@code type}'s properties that {@code binding} drops when it writes JSON,
   * by the same rules as {@link #droppedOnRead} applied to writing, write-only access included.
   */
  public static Set<String> droppedOnWrite(ObjectMapper binding, Class<?> type) {
    BeanDescription description = forSerialization(binding, type);
    JsonIgnoreProperties.Value ignorals =
        binding.serializationConfig().getDefaultPropertyIgnorals(type, description.getClassInfo());
    return dropped(
        binding.serializationConfig(),
        type,
        description,
        ignorals.findIgnoredForSerialization(),
        BeanPropertyDefinition::couldSerialize,
        Unusable.DROPS);
  }

  /** What a property this side cannot use says about its field. */
  private enum Unusable {
    /**
     * Nothing: the field is decided by its usable properties alone and kept when it has none. A
     * record component with no creator parameter is left for {@code ElicitationShape} to report as
     * a record not built through its canonical constructor, rather than passing as ignored.
     */
    ABSTAINS,
    /** The field is dropped unless a usable property keeps it: write-only access, for one. */
    DROPS
  }

  /**
   * The properties dropped by {@code ignored} (external names, as Jackson matches them), by the
   * inclusion list, or by the introspection itself.
   */
  private static Set<String> dropped(
      MapperConfig<?> config,
      Class<?> type,
      BeanDescription description,
      Set<String> ignored,
      Predicate<BeanPropertyDefinition> usable,
      Unusable unusable) {
    // Null when there is no inclusion list: every property is included.
    Set<String> included =
        config.getDefaultPropertyInclusions(type, description.getClassInfo()).getIncluded();
    // A getter and a setter with different names are two properties with one internal name: the
    // field is kept while one of them this side can use survives.
    Map<String, Boolean> kept = new HashMap<>();
    for (BeanPropertyDefinition property : description.findProperties()) {
      String name = property.getName();
      if (usable.test(property)) {
        boolean keep = !ignored.contains(name) && (included == null || included.contains(name));
        kept.merge(property.getInternalName(), keep, Boolean::logicalOr);
      } else if (unusable == Unusable.DROPS) {
        kept.merge(property.getInternalName(), false, Boolean::logicalOr);
      }
    }
    Set<String> dropped = new HashSet<>();
    kept.forEach((internalName, keep) -> {
      if (Boolean.FALSE.equals(keep)) {
        dropped.add(internalName);
      }
    });
    // Only known once findProperties() has collected the properties.
    dropped.addAll(description.getIgnoredPropertyNames());
    return Set.copyOf(dropped);
  }
}
