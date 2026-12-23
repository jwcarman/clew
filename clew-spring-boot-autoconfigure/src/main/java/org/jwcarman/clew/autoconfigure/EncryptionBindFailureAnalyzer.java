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
package org.jwcarman.clew.autoconfigure;

import java.util.stream.Collectors;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.UnboundConfigurationPropertiesException;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Reports a {@code clew.encryption} property that does not bind by its name and origin only. It
 * runs before Spring Boot's own analyzers, which print the value: there, a key that other servers
 * may still trust.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
class EncryptionBindFailureAnalyzer extends AbstractFailureAnalyzer<BindException> {

  private static final ConfigurationPropertyName ENCRYPTION =
      ConfigurationPropertyName.of("clew.encryption");

  @Override
  protected FailureAnalysis analyze(Throwable rootFailure, BindException cause) {
    ConfigurationPropertyName name = cause.getName();
    if (!ENCRYPTION.equals(name) && !ENCRYPTION.isAncestorOf(name)) {
      return null;
    }
    String description = name + " could not be bound. Its value is secret, so it is not shown.";
    String action =
        "Set clew.encryption.active-key to one key, and previous-keys to a list of keys, or"
            + " check its placeholders.";
    if (cause.getCause() instanceof UnboundConfigurationPropertiesException unbound) {
      description +=
          unbound.getUnboundProperties().stream()
              .map(property -> "%n    Not read: %s".formatted(property.getOrigin()))
              .collect(Collectors.joining());
      action = "The indexes must run from 0 without a gap, with one key at each.";
    }
    return new FailureAnalysis(description, action, cause);
  }
}
