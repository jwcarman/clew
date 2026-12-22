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
import java.util.List;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.core.context.SecurityContextImpl;

/**
 * One node of the multi-node tests: the clew starter, task tools that count their steps' runs in
 * {@link Probe}, and a filter that takes the caller's principal from {@value #USER_HEADER}. The
 * tests start it more than once in one JVM, each node with its own {@code clew.tasks.node-id}.
 * Spring's method-security proxy applies the {@code secured} tool's check on every run.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableMethodSecurity
public class MultiNodeApp {

  /** The test header a filter turns into the request's {@link Principal}. */
  private static final String SECURED_STEP = "secured";

  public static final String USER_HEADER = "X-Test-User";

  /**
   * The property that makes every task-runner thread without a context read as signed in as bob;
   * request threads are unaffected.
   */
  public static final String STALE_CONTEXT = "multinode.stale-context";

  /** Whose context the stale one is. */
  public static final String STALE_USER = "bob";

  /** The property that names this node; the tools count their runs under it. */
  public static final String NODE_ID = "clew.tasks.node-id";

  /**
   * The property that puts this node's task store behind a {@link StallingTaskStore}, so its
   * journal writes wait at its {@value Probe#JOURNAL} gate.
   */
  public static final String STALLED_JOURNAL = "multinode.stalled-journal";

  /** Static, so the post-processor is in place before the task store is created. */
  @Bean
  @ConditionalOnProperty(STALLED_JOURNAL)
  static BeanPostProcessor stalledJournal(Environment environment) {
    return new StallJournal(environment.getRequiredProperty(NODE_ID));
  }

  /** Puts the task store behind a {@link StallingTaskStore}. */
  private record StallJournal(String node) implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
      return bean instanceof TaskStore store ? new StallingTaskStore(node, store) : bean;
    }
  }

  @Bean
  Tools tools(Environment environment, ObjectProvider<SecurityContextHolderStrategy> holders) {
    return new Tools(
        environment.getRequiredProperty(NODE_ID),
        holders.getIfAvailable(SecurityContextHolder::getContextHolderStrategy));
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

  /**
   * Plants a stale context: a task's runner thread holding no authentication is read as signed in
   * as {@value #STALE_USER}, as a pooled thread would be that a previous request left its context
   * on. A run that took its caller from the holder rather than from the task's owner would see it,
   * and so would the method-security proxy. Request threads read the real caller.
   */
  @Bean
  @ConditionalOnProperty(STALE_CONTEXT)
  SecurityContextHolderStrategy staleContext() {
    return new StaleContextStrategy();
  }

  /**
   * The thread-local strategy, except that an empty context on a task's runner thread (named by
   * {@link ClewEngineAutoConfiguration#TASK_THREAD_PREFIX}) reads as the stale user's.
   */
  private static final class StaleContextStrategy implements SecurityContextHolderStrategy {

    private final ThreadLocal<SecurityContext> contexts = new ThreadLocal<>();

    @Override
    public void clearContext() {
      contexts.remove();
    }

    @Override
    public SecurityContext getContext() {
      SecurityContext held = contexts.get();
      if (held != null && held.getAuthentication() != null) {
        return held;
      }
      if (!onTaskRunner()) {
        // Spring's thread-local strategy: an empty context is created once and kept.
        if (held == null) {
          held = createEmptyContext();
          contexts.set(held);
        }
        return held;
      }
      SecurityContext stale = createEmptyContext();
      stale.setAuthentication(
          UsernamePasswordAuthenticationToken.authenticated(STALE_USER, null, List.of()));
      return stale;
    }

    private static boolean onTaskRunner() {
      return Thread.currentThread()
          .getName()
          .startsWith(ClewEngineAutoConfiguration.TASK_THREAD_PREFIX);
    }

    @Override
    public void setContext(SecurityContext context) {
      contexts.set(context);
    }

    @Override
    public SecurityContext createEmptyContext() {
      return new SecurityContextImpl();
    }
  }

  /** What the user is asked for. */
  public record Who(String name) {}

  /** The task tools; each step counts its runs on this node in {@link Probe}. */
  public static class Tools {

    private final String node;

    private final SecurityContextHolderStrategy holder;

    Tools(String node, SecurityContextHolderStrategy holder) {
      this.node = node;
      this.holder = holder;
    }

    @ClewTool(description = "Runs steps one and two, then step three, which waits at its gate")
    @ClewTask
    public String steps(ClewToolContext ctx) {
      String one = ctx.step("one", String.class, () -> Probe.ran(node, "one"));
      String two = ctx.step("two", String.class, () -> Probe.ran(node, "two"));
      String three = ctx.step("three", String.class, () -> Probe.ranThroughGate(node, "three"));
      return one + " " + two + " " + three;
    }

    @ClewTool(description = "Runs one step, which waits at its gate")
    @ClewTask
    public String hold(ClewToolContext ctx) {
      return ctx.step("hold", String.class, () -> Probe.ranThroughGate(node, "hold"));
    }

    @ClewTool(description = "Runs a step, asks for a name, then runs another step")
    @ClewTask
    public String ask(ClewToolContext ctx) {
      ctx.step("before", String.class, () -> Probe.ran(node, "before"));
      Who who = ctx.elicit("name", "What is your name?", Who.class).orElseThrow();
      ctx.step("after", String.class, () -> Probe.ran(node, "after"));
      return "Hello, " + who.name() + "!";
    }

    /** Only alice's: a run judged as the stale {@value MultiNodeApp#STALE_USER} is refused. */
    @ClewTool(description = "Runs one step, which records its caller and waits at its gate")
    @ClewTask
    @PreAuthorize("authentication.name == 'alice'")
    public String secured(ClewToolContext ctx) {
      return ctx.step(
          SECURED_STEP,
          String.class,
          () -> {
            Authentication caller = holder.getContext().getAuthentication();
            Probe.sawOwner(node, SECURED_STEP, caller == null ? null : caller.getName());
            return Probe.ranThroughGate(node, SECURED_STEP);
          });
    }

    @ClewTool(description = "Runs one step, which waits at its node's own gate, and names the node")
    @ClewTask
    public String zombie(ClewToolContext ctx) {
      return ctx.step("zombie", String.class, () -> Probe.ranThroughOwnGate(node, "zombie"));
    }

    @ClewTool(description = "Runs one step, which waits at its gate; a lost run fails the task")
    @ClewTask(onTakeover = TakeoverPolicy.FAIL)
    public String unrepeatable(ClewToolContext ctx) {
      return ctx.step(
          "unrepeatable", String.class, () -> Probe.ranThroughGate(node, "unrepeatable"));
    }

    @ClewTool(description = "Runs one step at once")
    @ClewTask
    public String quick(ClewToolContext ctx) {
      return ctx.step("quick", String.class, () -> Probe.ran(node, "quick"));
    }
  }
}
