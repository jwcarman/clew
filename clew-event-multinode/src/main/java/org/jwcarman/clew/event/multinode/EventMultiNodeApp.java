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

package org.jwcarman.clew.event.multinode;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.security.Principal;
import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.tool.ClewTool;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;

/**
 * One node of the multi-node event tests: the clew starter, an incident event that only {@value
 * #ALICE} may follow, a tool that publishes it, and a filter that takes the caller's principal from
 * {@value #USER_HEADER}. The tests start it more than once in one JVM.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
public class EventMultiNodeApp {

  /** The test header a filter turns into the request's {@link Principal}. */
  public static final String USER_HEADER = "X-Test-User";

  /** The one caller who may follow incidents. */
  public static final String ALICE = "alice";

  /** The team whose incidents the tests publish. */
  public static final String PAYMENTS = "payments";

  /** The event's name. */
  public static final String INCIDENT_OPENED = "incident_opened";

  /** The event. */
  @ClewEvent(
      name = INCIDENT_OPENED,
      description = "An incident was opened",
      input = IncidentSubscription.class)
  public record IncidentOpened(String id, String team) {}

  /** Whose incidents a subscriber gets. */
  public record IncidentSubscription(String team) {}

  @Bean
  IncidentAccess incidentAccess() {
    return new IncidentAccess();
  }

  @Bean
  Tools tools(ApplicationEventPublisher publisher) {
    return new Tools(publisher);
  }

  @Bean
  Filter headerPrincipal() {
    return (request, response, chain) -> {
      HttpServletRequest http = (HttpServletRequest) request;
      String user = http.getHeader(USER_HEADER);
      if (user == null) {
        chain.doFilter(request, response);
        return;
      }
      Principal principal = () -> user;
      chain.doFilter(
          new HttpServletRequestWrapper(http) {
            @Override
            public Principal getUserPrincipal() {
              return principal;
            }
          },
          response);
    };
  }

  /** Lets only {@value EventMultiNodeApp#ALICE} follow incidents. */
  public static class IncidentAccess
      implements ClewEventAccess<IncidentOpened, IncidentSubscription> {

    @Override
    public boolean allows(IncidentSubscription subscription, ClewEventContext ctx) {
      return ALICE.equals(ctx.identity().subject());
    }
  }

  /** The tool that publishes the event, on the node that is called. */
  public static class Tools {

    private final ApplicationEventPublisher publisher;

    Tools(ApplicationEventPublisher publisher) {
      this.publisher = publisher;
    }

    @ClewTool(description = "Opens an incident")
    public String publish(
        @Schema(description = "The incident's ID") String id,
        @Schema(description = "The team it belongs to") String team) {
      publisher.publishEvent(new IncidentOpened(id, team));
      return id;
    }
  }
}
