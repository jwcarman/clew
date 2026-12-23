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
package org.jwcarman.clew.autoconfigure.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.ParameterizedType;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.aopalliance.intercept.Joinpoint;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.autoconfigure.events.app.ByTeam;
import org.jwcarman.clew.autoconfigure.events.app.IncidentOpened;
import org.jwcarman.clew.autoconfigure.events.elsewhere.Elsewhere;
import org.jwcarman.clew.engine.event.EventBean;
import org.springframework.aop.framework.autoproxy.BeanNameAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.core.ResolvableType;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventBeanResolverTest {

  private final AnnotationConfigApplicationContext context =
      new AnnotationConfigApplicationContext();

  @AfterEach
  void close() {
    context.close();
  }

  record NoEvent(String id) {}

  record Offsets(Map<Integer, Long> byPartition) {}

  static class TeamAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class OtherTeamAccess extends TeamAccess {}

  static class NoEventAccess implements ClewEventAccess<NoEvent, ByTeam> {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** A class that leaves its types to whoever declares the bean. */
  static class AnyPredicate<E, S> implements ClewEventPredicate<E, S> {
    @Override
    public boolean accepts(E event, S subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class AnySource<C> implements ClewEventSource<IncidentOpened, ByTeam, C> {
    @Override
    public C head(ByTeam subscription, ClewEventContext ctx) {
      return null;
    }

    @Override
    public ClewEventPage<IncidentOpened, C> read(
        C after, ByTeam subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  abstract static class ListSource<T> extends AnySource<List<T>> {}

  static class OffsetsSource extends ListSource<Offsets> {}

  @Configuration(proxyBeanMethods = false)
  static class Declared {
    @Bean
    ClewEventAccess<IncidentOpened, ByTeam> lambda() {
      return (subscription, ctx) -> true;
    }

    @Bean
    AnyPredicate<IncidentOpened, Void> generic() {
      return new AnyPredicate<>();
    }
  }

  static class TeamPredicate extends AnyPredicate<IncidentOpened, ByTeam> {}

  /** A payload whose own type stays open. */
  record Pair<T>(T value) {}

  @Configuration(proxyBeanMethods = false)
  static class Scoped {
    @Bean
    @Scope(scopeName = "request", proxyMode = ScopedProxyMode.TARGET_CLASS)
    TeamAccess scoped() {
      return new TeamAccess();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Wildcards {
    @Bean
    ClewEventAccess<?, ?> wildcard() {
      return new TeamAccess();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class WildcardCursor {
    @Bean
    ClewEventSource<IncidentOpened, ByTeam, ?> source() {
      return new AnySource<Long>();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class BoundedCursor {
    @Bean
    ClewEventSource<IncidentOpened, ByTeam, ? extends Number> source() {
      return new AnySource<Long>();
    }
  }

  /** Bounds its cursor type, but leaves it to whoever declares the bean. */
  static class BoundedSource<C extends Number> extends AnySource<C> {}

  static class LongSource extends BoundedSource<Long> {}

  @Configuration(proxyBeanMethods = false)
  static class OpenBounded {
    @Bean
    <C extends Number> BoundedSource<C> source() {
      return new BoundedSource<>();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class TypedBounded {
    @Bean
    BoundedSource<Integer> source() {
      return new BoundedSource<>();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class ListCursor {
    @Bean
    AnySource<List<Long>> source() {
      return new AnySource<>();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class RecordCursor {
    @Bean
    AnySource<Offsets> source() {
      return new AnySource<>();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class NestedCursor {
    @Bean
    AnySource<Map<String, List<Offsets>>> source() {
      return new AnySource<>();
    }
  }

  static class OutsideAccess implements ClewEventAccess<Elsewhere, ByTeam> {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  private EventBeanResolver resolver(Class<?>... beans) {
    for (Class<?> bean : beans) {
      context.register(bean);
    }
    context.refresh();
    return new EventBeanResolver(
        context.getBeanFactory(), Map.of(IncidentOpened.class, "incident_opened"));
  }

  private EventBeanResolver.Beans incidentBeans(Class<?>... beans) {
    return resolver(beans).beansOf(IncidentOpened.class);
  }

  private void assertRefused(String message, Class<?>... beans) {
    assertThatThrownBy(() -> incidentBeans(beans))
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(message);
  }

  @Nested
  class Matching {

    @Test
    void an_event_without_beans_has_none() {
      EventBeanResolver.Beans beans = incidentBeans();

      assertThat(beans).isEqualTo(new EventBeanResolver.Beans(null, null, null, null));
    }

    @Test
    void a_class_is_matched_by_its_own_types() {
      EventBeanResolver.Beans beans = incidentBeans(TeamAccess.class);

      assertThat(beans.access())
          .isEqualTo(
              new EventBean<>(context.getBean(TeamAccess.class), TeamAccess.class, ByTeam.class));
    }

    @Test
    void lambda_and_generic_beans_are_matched_by_the_types_of_their_bean_methods() {
      EventBeanResolver.Beans beans = incidentBeans(Declared.class);

      assertThat(beans.access().bean()).isSameAs(context.getBean("lambda"));
      assertThat(beans.access().subscriptionType()).isEqualTo(ByTeam.class);
      assertThat(beans.predicate().beanClass()).isEqualTo(AnyPredicate.class);
      assertThat(beans.predicate().subscriptionType()).isEqualTo(Void.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void a_proxied_bean_keeps_its_proxy_and_the_class_its_author_wrote(boolean targetClass) {
      MethodInterceptor pass = Joinpoint::proceed;
      context.registerBean("pass", MethodInterceptor.class, () -> pass);
      context.registerBean(
          BeanNameAutoProxyCreator.class,
          () -> {
            BeanNameAutoProxyCreator creator = new BeanNameAutoProxyCreator();
            creator.setBeanNames("*TeamAccess");
            creator.setInterceptorNames("pass");
            creator.setProxyTargetClass(targetClass);
            return creator;
          });

      EventBean<ClewEventAccess<?, ?>> access = incidentBeans(TeamAccess.class).access();

      assertThat(AopUtils.isCglibProxy(access.bean())).isEqualTo(targetClass);
      assertThat(AopUtils.isJdkDynamicProxy(access.bean())).isNotEqualTo(targetClass);
      assertThat(access.beanClass()).isEqualTo(TeamAccess.class);
      assertThat(access.subscriptionType()).isEqualTo(ByTeam.class);
    }

    @Test
    void a_cursor_type_inherited_through_type_variables_is_whole() {
      EventBeanResolver.Beans beans = incidentBeans(OffsetsSource.class);

      assertThat(beans.cursorType())
          .isInstanceOfSatisfying(
              ParameterizedType.class,
              type -> {
                assertThat(type.getRawType()).isEqualTo(List.class);
                assertThat(type.getActualTypeArguments()).containsExactly(Offsets.class);
              });
    }
  }

  static Stream<Arguments> concrete_cursor_types() {
    String offsets = Offsets.class.getName();
    return Stream.of(
        Arguments.of(LongSource.class, "java.lang.Long"),
        Arguments.of(TypedBounded.class, "java.lang.Integer"),
        Arguments.of(RecordCursor.class, offsets),
        Arguments.of(ListCursor.class, "java.util.List<java.lang.Long>"),
        Arguments.of(
            NestedCursor.class,
            "java.util.Map<java.lang.String, java.util.List<" + offsets + ">>"));
  }

  @ParameterizedTest
  @MethodSource("concrete_cursor_types")
  void a_concrete_cursor_type_is_accepted(Class<?> bean, String cursorType) {
    assertThat(incidentBeans(bean).cursorType().getTypeName()).isEqualTo(cursorType);
  }

  @Test
  void a_cursor_type_is_judged_without_the_payload() {
    RootBeanDefinition definition = new RootBeanDefinition(AnySource.class);
    definition.setTargetType(
        ResolvableType.forClassWithGenerics(
            ClewEventSource.class, Pair.class, ByTeam.class, Long.class));
    context.registerBeanDefinition("source", definition);
    context.refresh();

    EventBeanResolver resolver =
        new EventBeanResolver(context.getBeanFactory(), Map.of(Pair.class, "pair"));

    assertThat(resolver.beansOf(Pair.class).cursorType()).isEqualTo(Long.class);
  }

  @Nested
  class In_a_parent_context {

    private final AnnotationConfigApplicationContext parent =
        new AnnotationConfigApplicationContext();

    @AfterEach
    void close() {
      parent.close();
    }

    private void parent(Class<?> bean) {
      parent.registerBean("inParent", bean);
      parent.refresh();
      context.setParent(parent);
    }

    @Test
    void an_access_bean_is_found() {
      parent(TeamAccess.class);

      assertThat(incidentBeans().access().bean()).isSameAs(parent.getBean("inParent"));
    }

    @Test
    void a_predicate_is_found() {
      parent(TeamPredicate.class);

      assertThat(incidentBeans().predicate().bean()).isSameAs(parent.getBean("inParent"));
    }

    @Test
    void a_source_is_found_with_its_cursor_type() {
      parent(OffsetsSource.class);

      EventBeanResolver.Beans beans = incidentBeans();

      assertThat(beans.source().bean()).isSameAs(parent.getBean("inParent"));
      assertThat(beans.cursorType()).isInstanceOf(ParameterizedType.class);
    }

    @Test
    void a_second_access_bean_for_the_event_is_refused() {
      parent(OtherTeamAccess.class);

      assertRefused(
          "Event 'incident_opened' has two ClewEventAccess beans: %s and %s; keep one"
              .formatted(TeamAccess.class.getName(), OtherTeamAccess.class.getName()),
          TeamAccess.class);
    }
  }

  @Nested
  class Refusals {

    @Test
    void a_scoped_proxy() {
      assertRefused(
          "ClewEventAccess %s (bean 'scoped') has a scoped proxy; an event's bean must be a singleton"
              .formatted(TeamAccess.class.getName()),
          Scoped.class);
    }

    @Test
    void two_beans_of_a_kind_for_one_event() {
      assertRefused(
          "Event 'incident_opened' has two ClewEventAccess beans: %s and %s; keep one"
              .formatted(TeamAccess.class.getName(), OtherTeamAccess.class.getName()),
          TeamAccess.class,
          OtherTeamAccess.class);
    }

    @Test
    void a_bean_for_a_type_that_is_no_event() {
      assertRefused(
          "ClewEventAccess %s is for %s, which has no @ClewEvent"
              .formatted(NoEventAccess.class.getName(), NoEvent.class.getName()),
          NoEventAccess.class);
    }

    @Test
    void a_bean_for_an_event_outside_the_packages() {
      assertRefused(
          ("ClewEventAccess %s is for %s, which is outside the packages clew searches"
                  + " (@AutoConfigurationPackage(basePackages = …) on a configuration class adds"
                  + " one)")
              .formatted(OutsideAccess.class.getName(), Elsewhere.class.getName()),
          OutsideAccess.class);
    }

    @Test
    void a_bean_whose_types_its_definition_does_not_say() {
      assertRefused(
          ("ClewEventAccess %s (bean 'wildcard'): the types it is for cannot be resolved; declare"
                  + " it as a class that names them, or as a @Bean method with a full generic"
                  + " return type, such as ClewEventAccess<OrderShipped, OrderSubscription>")
              .formatted(TeamAccess.class.getName()),
          Wildcards.class);
    }

    @Test
    void a_wildcard_cursor_type() {
      assertRefused(notConcrete("?"), WildcardCursor.class);
    }

    @Test
    void a_bounded_wildcard_cursor_type() {
      assertRefused(notConcrete("? extends java.lang.Number"), BoundedCursor.class);
    }

    @Test
    void a_cursor_type_left_open_by_a_generic_class() {
      assertRefused(notConcrete("C"), AnySource.class);
    }

    @ParameterizedTest
    @ValueSource(classes = {BoundedSource.class, OpenBounded.class})
    void a_bounded_cursor_type_left_open(Class<?> bean) {
      assertRefused(notConcrete(BoundedSource.class, "C"), bean);
    }

    @Test
    void a_raw_cursor_type() {
      RootBeanDefinition definition = new RootBeanDefinition(AnySource.class);
      definition.setTargetType(
          ResolvableType.forClassWithGenerics(
              ClewEventSource.class, IncidentOpened.class, ByTeam.class, List.class));
      context.registerBeanDefinition("source", definition);

      assertRefused(notConcrete("java.util.List"));
    }

    private String notConcrete(String type) {
      return notConcrete(AnySource.class, type);
    }

    private String notConcrete(Class<?> source, String type) {
      return ("ClewEventSource %s: cursor type %s is not concrete; declare a class or record the"
              + " JsonMapper can read and write")
          .formatted(source.getName(), type);
    }
  }
}
