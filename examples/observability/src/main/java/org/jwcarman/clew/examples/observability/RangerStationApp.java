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
package org.jwcarman.clew.examples.observability;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Ranger station: a small MCP server whose spans, metrics and logs go to Grafana over OTLP. With
 * {@code trailhead.traffic.enabled=true} it calls itself, so the dashboard has something to show.
 */
@SpringBootApplication
@EnableScheduling
public class RangerStationApp {

  public static void main(String[] args) {
    SpringApplication.run(RangerStationApp.class, args);
  }
}
