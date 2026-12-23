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

import java.io.Serial;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.TranslatedError;

/**
 * The registered {@link ClewExceptionTranslator}s, resolved per exception class.
 *
 * <p>The translator for the nearest class in the thrown exception's superclass chain wins; among
 * translators for the same class the earliest in the given list wins. Each class is resolved once
 * and cached, so a request does no repeated searching.
 *
 * <p><strong>A supported override point in an internal package.</strong> A user bean of this type
 * replaces clew's, which collects every {@link ClewExceptionTranslator} bean in Spring order. Users
 * may rely on the {@link #ExceptionTranslators(List)} constructor and the resolution rule above, so
 * they can choose exactly which translators apply and in what order. The lookup methods remain
 * internal and may change in any minor version.
 */
public final class ExceptionTranslators {

  private final Map<Class<?>, ClewExceptionTranslator<?>> byType = new HashMap<>();
  private final ClassValue<Optional<ClewExceptionTranslator<?>>> resolved =
      new ClassValue<>() {
        @Override
        protected Optional<ClewExceptionTranslator<?>> computeValue(Class<?> type) {
          for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            ClewExceptionTranslator<?> translator = byType.get(c);
            if (translator != null) {
              return Optional.of(translator);
            }
          }
          return Optional.empty();
        }
      };

  /** Creates the registry from translators in priority order; an empty list is valid. */
  public ExceptionTranslators(List<ClewExceptionTranslator<?>> translators) {
    for (ClewExceptionTranslator<?> translator : Objects.requireNonNull(translators)) {
      Objects.requireNonNull(translator, "translator");
      byType.putIfAbsent(
          Objects.requireNonNull(translator.exceptionType(), "exceptionType"), translator);
    }
  }

  /** Returns the translator that handles {@code type}, if any. */
  public Optional<ClewExceptionTranslator<?>> find(Class<? extends Throwable> type) {
    return resolved.get(type);
  }

  /**
   * Translates {@code exception} with the translator that handles its class, or returns empty if
   * none does.
   *
   * @throws RuntimeException whatever the translator throws
   * @throws RuntimeException for which {@link #returnedNull(RuntimeException)} is true, if the
   *     translator returned null
   */
  public Optional<TranslatedError> translate(Throwable exception) {
    return find(exception.getClass()).map(translator -> apply(translator, exception));
  }

  private static <E extends Throwable> TranslatedError apply(
      ClewExceptionTranslator<E> translator, Throwable exception) {
    TranslatedError translated = translator.translate(translator.exceptionType().cast(exception));
    if (translated == null) {
      throw new TranslatorReturnedNull();
    }
    return translated;
  }

  /**
   * Returns whether {@code translatorFailure}, thrown by {@link #translate(Throwable)}, means the
   * translator returned null rather than threw.
   */
  public static boolean returnedNull(RuntimeException translatorFailure) {
    return translatorFailure instanceof TranslatorReturnedNull;
  }

  /** Signals that a translator returned null instead of an error. */
  static final class TranslatorReturnedNull extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    TranslatorReturnedNull() {
      super("translator returned null");
    }
  }
}
