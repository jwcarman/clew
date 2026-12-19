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
package org.jwcarman.clew.autoconfigure.stdio;

import java.time.Duration;
import org.jwcarman.clew.autoconfigure.BannerTransport;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.stdio.StdioSettings;
import org.jwcarman.clew.stdio.StdioTransport;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Auto-configures the stdio transport whenever {@code clew-stdio} is on the classpath and the
 * application is not a web application, unless {@code clew.stdio.enabled} is {@code false}. Inside
 * a {@code @SpringBootTest} context it stays off unless {@code clew.stdio.enabled} is {@code true},
 * since standard input and output belong to the test runner there. A web application (for example
 * one with both clew starters) serves HTTP only; {@link StdioOutputGuard} logs that stdio is off.
 *
 * <p>The transport reads standard input on the thread that runs the application's runners (the main
 * thread), from an {@link ApplicationRunner}, so it starts once the context has refreshed. When
 * standard input ends, and the requests still running have answered or been cancelled, the runner
 * closes the application context, and the JVM exits without {@code System.exit}. It writes to the
 * real standard output that {@link StdioOutputGuard} captured. A user {@link StdioSettings} bean
 * replaces the settings bound from {@code clew.stdio.*}.
 *
 * <p>Every stdio request is anonymous: the one client that launched the process has no credential
 * to resolve, and tasks belong to the anonymous owner. {@code clew-stdio} is an optional dependency
 * of the auto-configuration; only this package refers to its types.
 */
@AutoConfiguration(after = ClewEngineAutoConfiguration.class)
@ConditionalOnClass(StdioTransport.class)
@ConditionalOnNotWebApplication
@Conditional(OnStdioWantedCondition.class)
@EnableConfigurationProperties(ClewStdioProperties.class)
public class ClewStdioAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean
  StdioSettings clewStdioSettings(ClewStdioProperties properties) {
    return toSettings(properties);
  }

  /** Standard input and the real standard output, unless a test supplies its own. */
  @Bean
  @ConditionalOnMissingBean
  StdioStreams clewStdioStreams() {
    return new StdioStreams(System.in, StdioOutputGuard.protocolOut());
  }

  /** What the startup banner says about this transport. */
  @Bean
  BannerTransport clewStdioBannerTransport() {
    return new BannerTransport("stdio");
  }

  @Bean(destroyMethod = "close")
  StdioTransport clewStdioTransport(
      ClewEngine engine, StdioStreams streams, StdioSettings settings) {
    return new StdioTransport(
        engine, JsonRpcCodec.wireMapper(), streams.in(), streams.out(), settings);
  }

  /**
   * Serves standard input until it ends, then closes the application context. It runs last and
   * blocks, so runners ordered after it run only once the context has closed.
   */
  @Bean
  @Order(Ordered.LOWEST_PRECEDENCE)
  ApplicationRunner clewStdioRunner(
      StdioTransport transport, ConfigurableApplicationContext context) {
    return _ -> {
      transport.run();
      context.close();
    };
  }

  /**
   * Maps the {@code clew.stdio.*} properties onto the transport's settings.
   *
   * @throws IllegalArgumentException if the line limit is not positive or exceeds {@link
   *     StdioSettings#MAX_MESSAGE_BYTES_LIMIT}, or the grace is not positive
   */
  static StdioSettings toSettings(ClewStdioProperties properties) {
    long bytes = properties.maxMessageBytes().toBytes();
    if (bytes <= 0 || bytes > StdioSettings.MAX_MESSAGE_BYTES_LIMIT) {
      throw new IllegalArgumentException(
          "clew.stdio.max-message-bytes must be between 1 and %d bytes, but is %d"
              .formatted(StdioSettings.MAX_MESSAGE_BYTES_LIMIT, bytes));
    }
    Duration grace = properties.shutdownGrace();
    if (grace.isNegative() || grace.isZero()) {
      throw new IllegalArgumentException(
          "clew.stdio.shutdown-grace must be positive, but is " + grace);
    }
    return new StdioSettings((int) bytes, grace);
  }
}
