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

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewCompletion;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.api.ClewResourceTemplate;
import org.jwcarman.clew.api.ClewTool;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHandlerScannerRegistrationLogTest {

  /** One handler of every kind. */
  public static class Handlers {
    @ClewTool(name = "get-weather")
    public String weather(String city) {
      return city;
    }

    @ClewPrompt(name = "greeting")
    public String greeting(String name) {
      return name;
    }

    @ClewResource(uri = "config://app", name = "app-config")
    public String config() {
      return "{}";
    }

    @ClewResourceTemplate(uriTemplate = "files://{+path}", name = "file")
    public String file(String path) {
      return path;
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name) {
      return List.of(name);
    }
  }

  private static List<ILoggingEvent> debugLogs(Level level) {
    return LogCapture.capture(
        ClewHandlerScanner.class,
        level,
        () ->
            new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class))
                .withBean(Handlers.class)
                .run(context -> assertThat(context).hasNotFailed()));
  }

  private static List<String> registrations(List<ILoggingEvent> events) {
    return events.stream()
        .filter(event -> event.getLevel() == Level.DEBUG)
        .map(ILoggingEvent::getFormattedMessage)
        .filter(message -> message.startsWith("Registered ") && message.contains(" → "))
        .toList();
  }

  @Test
  void each_handler_logs_one_debug_line_naming_its_kind_name_and_method() {
    String bean = Handlers.class.getName();

    assertThat(registrations(debugLogs(Level.DEBUG)))
        .containsExactly(
            "Registered tool 'get-weather' → " + bean + ".weather",
            "Registered prompt 'greeting' → " + bean + ".greeting",
            "Registered resource 'app-config' → " + bean + ".config",
            "Registered resource template 'file' → " + bean + ".file",
            "Registered completion 'greeting:name' → " + bean + ".names");
  }

  @Test
  void nothing_is_logged_per_handler_above_debug() {
    assertThat(registrations(debugLogs(Level.INFO))).isEmpty();
    assertThat(debugLogs(Level.INFO)).isEmpty();
  }
}
