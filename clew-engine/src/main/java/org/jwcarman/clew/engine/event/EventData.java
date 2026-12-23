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
package org.jwcarman.clew.engine.event;

import java.lang.reflect.Type;
import java.util.Objects;
import java.util.function.Supplier;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.internal.NonFiniteNumber;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.node.ObjectNode;

/**
 * How events pass through the application's mapper: read back from the JSON it wrote, and written
 * as the {@code data} a poll returns.
 */
final class EventData {

  private static final Logger LOG = LoggerFactory.getLogger(EventData.class);

  private final ObjectMapper binding;
  private final HandlerFailures failures;

  /**
   * Creates the writer.
   *
   * @param binding the application's mapper
   * @param failures answers for a payload record that throws
   */
  EventData(ObjectMapper binding, HandlerFailures failures) {
    this.binding = Objects.requireNonNull(binding, "binding");
    this.failures = Objects.requireNonNull(failures, "failures").withoutExceptionMessages();
  }

  /**
   * Returns the reader of what {@code binding} wrote as a {@code type}: a payload or a position. It
   * has the mapper's own settings, and reads decimals exactly, also into a component of no fixed
   * type.
   */
  static ObjectReader reader(ObjectMapper binding, Type type) {
    return binding
        .readerFor(binding.constructType(type))
        .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
  }

  /**
   * Returns the payload as the mapper writes it now, not as it was stored: a component hidden since
   * then is left out.
   *
   * @param name the event's name
   * @param payload the payload record
   * @param occurrence names the occurrence in the log, such as {@code stored event 'E-1'}
   * @throws JsonRpcException if the payload record throws, or has a number JSON cannot carry
   */
  ObjectNode write(String name, Object payload, Supplier<String> occurrence) {
    try {
      ObjectNode data = binding.valueToTree(payload);
      NonFiniteNumber.refuse(data, "payload");
      return data;
    } catch (NonFiniteNumber _) {
      LOG.warn(
          "Event '{}': the payload of {} has a number that is not finite, which JSON cannot carry;"
              + " the client was told only \"{}\"",
          name,
          occurrence.get(),
          ErrorCodes.INTERNAL_ERROR_MESSAGE);
      throw new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    } catch (RuntimeException e) {
      throw failures.toProtocolFailure("event '" + name + "'", thrownByAccessor(e));
    }
  }

  /** What the record's accessor threw, without the mapper's wrapper, as a filter would see it. */
  private static RuntimeException thrownByAccessor(RuntimeException e) {
    return e instanceof JacksonException && e.getCause() instanceof RuntimeException cause
        ? cause
        : e;
  }
}
