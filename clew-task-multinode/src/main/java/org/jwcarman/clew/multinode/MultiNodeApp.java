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

package org.jwcarman.clew.multinode;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.security.Principal;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * One node of the multi-node tests: the clew starter, task tools that count their steps' runs in
 * {@link Probe}, and a filter that takes the caller's principal from {@value #USER_HEADER}. The
 * tests start it more than once in one JVM, each node with its own {@code clew.tasks.node-id}.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
public class MultiNodeApp {

  /** The test header a filter turns into the request's {@link Principal}. */
  public static final String USER_HEADER = "X-Test-User";

  /** The property that names this node; the tools count their runs under it. */
  public static final String NODE_ID = "clew.tasks.node-id";

  @Bean
  Tools tools(Environment environment) {
    return new Tools(environment.getRequiredProperty(NODE_ID));
  }

  @Bean
  Filter headerPrincipal() {
    return (request, response, chain) -> {
      String user = ((HttpServletRequest) request).getHeader(USER_HEADER);
      if (user == null) {
        chain.doFilter(request, response);
        return;
      }
      Principal principal = () -> user;
      chain.doFilter(
          new HttpServletRequestWrapper((HttpServletRequest) request) {
            @Override
            public Principal getUserPrincipal() {
              return principal;
            }
          },
          response);
    };
  }

  /** What the user is asked for. */
  public record Who(String name) {}

  /** The task tools; each step counts its runs on this node in {@link Probe}. */
  public static class Tools {

    private final String node;

    Tools(String node) {
      this.node = node;
    }

    @ClewTool(description = "Runs steps one and two, then step three, which waits at its gate")
    @ClewTask
    public String steps(ClewContext ctx) {
      String one = ctx.step("one", String.class, () -> Probe.ran(node, "one"));
      String two = ctx.step("two", String.class, () -> Probe.ran(node, "two"));
      String three = ctx.step("three", String.class, () -> Probe.ranThroughGate(node, "three"));
      return one + " " + two + " " + three;
    }

    @ClewTool(description = "Runs one step, which waits at its gate")
    @ClewTask
    public String hold(ClewContext ctx) {
      return ctx.step("hold", String.class, () -> Probe.ranThroughGate(node, "hold"));
    }

    @ClewTool(description = "Runs a step, asks for a name, then runs another step")
    @ClewTask
    public String ask(ClewContext ctx) {
      ctx.step("before", String.class, () -> Probe.ran(node, "before"));
      Who who = ctx.elicitOrThrow("name", "What is your name?", Who.class);
      ctx.step("after", String.class, () -> Probe.ran(node, "after"));
      return "Hello, " + who.name() + "!";
    }

    @ClewTool(description = "Runs one step, which records its caller and waits at its gate")
    @ClewTask
    @PreAuthorize("isAuthenticated()")
    public String secured(ClewContext ctx) {
      return ctx.step(
          "secured",
          String.class,
          () -> {
            Authentication caller = SecurityContextHolder.getContext().getAuthentication();
            Probe.sawOwner(node, "secured", caller == null ? null : caller.getName());
            return Probe.ranThroughGate(node, "secured");
          });
    }

    @ClewTool(description = "Runs one step at once")
    @ClewTask
    public String quick(ClewContext ctx) {
      return ctx.step("quick", String.class, () -> Probe.ran(node, "quick"));
    }
  }
}
