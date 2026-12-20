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
package org.jwcarman.clew.autoconfigure.security;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.aop.Advisor;
import org.springframework.aop.Pointcut;
import org.springframework.aop.PointcutAdvisor;
import org.springframework.aop.framework.Advised;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.access.prepost.PreFilter;
import org.springframework.security.authorization.method.AuthorizationAdvisor;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * Fails startup when a handler carries a method-security annotation that no Spring Security
 * method-security proxy on its bean applies, so the check would be skipped.
 *
 * <p>An annotation is covered when the bean is a proxy with a Spring Security advisor (an {@link
 * AuthorizationAdvisor}, or a {@link PointcutAdvisor} whose advice is one) whose own pointcut
 * matches the {@link MethodSecurityProbes} method that carries only that annotation, does not match
 * the probe that carries nothing, and matches the handler's method. Asking per annotation rather
 * than per method is what tells a {@code @Secured}-only proxy apart from one that also applies the
 * handler's {@code @PreAuthorize}. The usual failure is no proxy at all: the auto-proxy creator
 * proxies a bean only for advisors that can match it.
 *
 * <p>The attacker is a misconfiguration (no {@code @EnableMethodSecurity}, a flag left off, {@code
 * AdviceMode.ASPECTJ}, or a handler bean created before the auto-proxy creator) that would leave a
 * declared check unenforced.
 */
final class AdvisorCoverage {

  /**
   * Each annotation type the check knows, by name, with the {@link MethodSecurityProbes} method
   * that carries it alone, in the order a failure lists them.
   */
  static final SequencedMap<String, String> PROBES = probes();

  /** The pre/post annotations, which need {@code prePostEnabled}. */
  private static final Set<String> PRE_POST =
      Set.of(
          PreAuthorize.class.getName(),
          PostAuthorize.class.getName(),
          PreFilter.class.getName(),
          PostFilter.class.getName());

  private static final String SECURED = Secured.class.getName();

  /**
   * Each probe method, by the annotation type it carries. Without Jakarta Annotations the JVM drops
   * the JSR-250 probes' annotations, so no advisor that looks at annotations matches them and a
   * JSR-250 type counts as uncovered: the check fails closed. Whether a handler's JSR-250
   * annotations are looked for at all is {@link MethodSecurityHandlerAccess}'s decision alone.
   */
  private final Map<String, Method> probeMethods = new LinkedHashMap<>();

  private final Method none;

  /** Reads each probe method once. */
  AdvisorCoverage() {
    PROBES.forEach((type, name) -> probeMethods.put(type, probe(name)));
    this.none = probe("none");
  }

  private static SequencedMap<String, String> probes() {
    SequencedMap<String, String> probes = new LinkedHashMap<>();
    probes.put(PreAuthorize.class.getName(), "preAuthorize");
    probes.put(PostAuthorize.class.getName(), "postAuthorize");
    probes.put(PreFilter.class.getName(), "preFilter");
    probes.put(PostFilter.class.getName(), "postFilter");
    probes.put(Secured.class.getName(), "secured");
    probes.put(MethodSecurityHandlerAccess.ROLES_ALLOWED, "rolesAllowed");
    probes.put(MethodSecurityHandlerAccess.PERMIT_ALL, "permitAll");
    probes.put(MethodSecurityHandlerAccess.DENY_ALL, "denyAll");
    return Collections.unmodifiableSequencedMap(probes);
  }

  private static Method probe(String name) {
    return ReflectionUtils.findMethod(MethodSecurityProbes.class, name);
  }

  /**
   * Requires that a Spring Security method-security proxy on {@code bean} applies each of {@code
   * annotationTypes} to {@code method}.
   *
   * @param handler the handler, as a startup error names it
   * @param method the handler method
   * @param userClass the class that declares the handler, not its proxy
   * @param bean the bean clew calls, which is the proxy when there is one
   * @param annotationTypes the fully qualified names of the annotations the handler carries; a type
   *     with no probe counts as uncovered
   * @throws IllegalStateException naming every annotation no proxy applies, and the fix
   */
  void require(
      String handler, Method method, Class<?> userClass, Object bean, Set<String> annotationTypes) {
    List<Pointcut> pointcuts = annotationPointcuts(bean);
    List<String> uncovered =
        Stream.concat(
                PROBES.keySet().stream().filter(annotationTypes::contains),
                annotationTypes.stream().filter(type -> !PROBES.containsKey(type)).sorted())
            .filter(type -> !covered(type, pointcuts, method, userClass))
            .toList();
    if (!uncovered.isEmpty()) {
      throw new IllegalStateException(
          ("%s carries %s, which no Spring Security method-security proxy applies to it, so the"
                  + " check would be skipped. Annotate a @Configuration class with %s, in its"
                  + " default proxy mode (not AdviceMode.ASPECTJ).")
              .formatted(handler, names(uncovered), fix(uncovered)));
    }
  }

  /**
   * Whether one of {@code pointcuts} matches both the probe of {@code type} and the handler method;
   * never for a type with no probe.
   */
  private boolean covered(
      String type, List<Pointcut> pointcuts, Method method, Class<?> userClass) {
    Method probe = probeMethods.get(type);
    return probe != null
        && pointcuts.stream()
            .anyMatch(pointcut ->
                matches(pointcut, probe, MethodSecurityProbes.class)
                    && matches(pointcut, method, userClass));
  }

  /**
   * The pointcuts of {@code bean}'s Spring Security advisors that look at annotations: an advisor
   * that also matches the probe carrying none (a catch-all) is not counted.
   */
  private List<Pointcut> annotationPointcuts(Object bean) {
    if (!(bean instanceof Advised advised)) {
      return List.of();
    }
    return Arrays.stream(advised.getAdvisors())
        .filter(AdvisorCoverage::isSecurityAdvisor)
        .map(advisor -> ((PointcutAdvisor) advisor).getPointcut())
        .filter(pointcut -> !matches(pointcut, none, MethodSecurityProbes.class))
        .toList();
  }

  /**
   * Whether {@code advisor} is Spring Security's: an {@link AuthorizationAdvisor} itself, or the
   * wrapper {@code @EnableMethodSecurity} registers, whose advice is one.
   */
  private static boolean isSecurityAdvisor(Advisor advisor) {
    return advisor instanceof PointcutAdvisor pointcutAdvisor
        && (pointcutAdvisor instanceof AuthorizationAdvisor
            || pointcutAdvisor.getAdvice() instanceof AuthorizationAdvisor);
  }

  private static boolean matches(Pointcut pointcut, Method method, Class<?> type) {
    return pointcut.getClassFilter().matches(type)
        && pointcut.getMethodMatcher().matches(method, type);
  }

  /** {@code @A}, {@code @A and @B}, or {@code @A, @B and @C}. */
  private static String names(List<String> types) {
    List<String> names = types.stream().map(type -> "@" + ClassUtils.getShortName(type)).toList();
    if (names.size() == 1) {
      return names.getFirst();
    }
    return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
  }

  /** {@code @EnableMethodSecurity} with the flags {@code uncovered} needs. */
  private static String fix(List<String> uncovered) {
    List<String> flags = new ArrayList<>(2);
    if (uncovered.contains(SECURED)) {
      flags.add("securedEnabled = true");
    }
    if (uncovered.stream().anyMatch(MethodSecurityHandlerAccess.JSR_250::contains)) {
      flags.add("jsr250Enabled = true");
    }
    String fix =
        flags.isEmpty()
            ? "@EnableMethodSecurity"
            : "@EnableMethodSecurity(" + String.join(", ", flags) + ")";
    return uncovered.stream().anyMatch(PRE_POST::contains)
        ? fix + " (prePostEnabled must stay true)"
        : fix;
  }
}
