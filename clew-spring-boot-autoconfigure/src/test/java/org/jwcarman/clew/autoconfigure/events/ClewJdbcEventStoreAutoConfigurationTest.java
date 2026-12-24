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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.autoconfigure.events.published.Published;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.jwcarman.clew.event.jdbc.JdbcEventStore;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.init.DataSourceScriptDatabaseInitializer;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewJdbcEventStoreAutoConfigurationTest {

  private static final String STORE = "clew.events.store=";
  private static final String PREFIX = "clew.events.jdbc.table-prefix=";
  private static final String SCRIPT = "classpath:org/jwcarman/clew/event/jdbc/schema-h2.sql";

  private final ApplicationContextRunner withoutDataSource =
      new ApplicationContextRunner()
          .withPropertyValues("clew.tasks.store=memory", "clew.events.enabled=true")
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewEventsAutoConfiguration.class,
                  ClewJdbcEventStoreAutoConfiguration.class))
          .withInitializer(context ->
              AutoConfigurationPackages.register(
                  (BeanDefinitionRegistry) context, Published.class.getPackageName()));

  /** Boot's embedded H2, with no table: nothing creates one. */
  private final ApplicationContextRunner withoutTables =
      withoutDataSource.withConfiguration(
          AutoConfigurations.of(
              DataSourceAutoConfiguration.class,
              DataSourceTransactionManagerAutoConfiguration.class));

  /** Boot's embedded H2, with the tables created by spring.sql.init from the shipped script. */
  private final ApplicationContextRunner withTables =
      withoutTables
          .withConfiguration(AutoConfigurations.of(DataSourceInitializationAutoConfiguration.class))
          .withPropertyValues("spring.sql.init.schema-locations=" + SCRIPT);

  /** The messages of a failed startup's own failures, which Spring wraps. */
  private static Stream<String> refusals(AssertableApplicationContext context) {
    return Stream.iterate(context.getStartupFailure(), Objects::nonNull, Throwable::getCause)
        .filter(IllegalStateException.class::isInstance)
        .map(Throwable::getMessage);
  }

  @Nested
  class Selection {

    @ParameterizedTest
    @ValueSource(strings = {"clew.unset=", STORE + "jdbc", STORE + "JDBC"})
    void the_module_is_used_unless_another_store_is_named(String property) {
      withTables
          .withPropertyValues(property)
          .run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
            assertThat(context.getBean(EventStore.class)).isInstanceOf(JdbcEventStore.class);
          });
    }

    @Test
    void the_read_timeout_binds_from_the_property() {
      withTables
          .withPropertyValues("clew.events.jdbc.read-timeout=500ms")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .hasMessage("readTimeout must be at least 1s, not PT0.5S"));
    }

    @Test
    void memory_can_be_named() {
      withoutDataSource
          .withPropertyValues(STORE + "memory")
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(InMemoryEventStore.class));
    }

    @Test
    void a_blank_name_is_not_taken_for_the_module() {
      withTables
          .withPropertyValues(STORE)
          .run(context ->
              assertThat(refusals(context))
                  .contains(
                      "clew.events.store is blank; set it to memory, redis, jdbc, kafka or nats, or"
                          + " remove it"));
    }

    @Test
    void an_application_store_replaces_it() {
      withoutDataSource
          .withBean("own", EventStore.class, () -> new InMemoryEventStore(Clock.systemUTC(), 1))
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(InMemoryEventStore.class));
    }

    @Test
    void without_the_module_events_stay_in_memory() {
      withTables
          .withClassLoader(new FilteredClassLoader(JdbcEventStore.class))
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(InMemoryEventStore.class));
    }

    @Test
    void with_events_off_nothing_looks_for_the_database() {
      withoutDataSource
          .withPropertyValues("clew.events.enabled=false")
          .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(EventStore.class));
    }

    @Test
    void the_store_class_the_condition_probes_is_a_native_hint() {
      assertThat(ProbedNames.all()).contains(ClewEventStores.JDBC_STORE_CLASS);
      assertThat(JdbcEventStore.class.getName()).isEqualTo(ClewEventStores.JDBC_STORE_CLASS);
    }
  }

  @Nested
  class What_it_needs {

    @Test
    void without_a_data_source_startup_fails_naming_it() {
      withoutDataSource.run(context ->
          assertThat(context)
              .getFailure()
              .rootCause()
              .isInstanceOf(NoSuchBeanDefinitionException.class)
              .hasMessageContaining("javax.sql.DataSource"));
    }

    @Test
    void without_a_transaction_manager_startup_fails_naming_it() {
      withoutDataSource
          .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(NoSuchBeanDefinitionException.class)
                  .hasMessageContaining(PlatformTransactionManager.class.getName()));
    }

    @Test
    void without_the_tables_startup_fails_naming_the_script_and_the_property() {
      withoutTables.run(context ->
          assertThat(refusals(context))
              .contains(
                  "The JDBC event store's tables 'clew_event' and 'clew_event_counter' do not both"
                      + " exist, or not as clew's script creates them. Create them with "
                      + SCRIPT
                      + ", through Flyway, Liquibase or by hand, or with"
                      + " spring.sql.init.mode=always and spring.sql.init.schema-locations="
                      + SCRIPT
                      + "; or set clew.events.jdbc.table-prefix to the prefix of the tables you"
                      + " created."));
    }

    @Test
    void a_table_that_lacks_a_column_fails_startup() {
      DataSource dataSource =
          new DriverManagerDataSource("jdbc:h2:mem:lacking;DB_CLOSE_DELAY=-1", "sa", "");
      JdbcTemplate jdbc = new JdbcTemplate(dataSource);
      new ResourceDatabasePopulator(new ClassPathResource(SCRIPT.substring("classpath:".length())))
          .execute(dataSource);
      jdbc.execute("ALTER TABLE clew_event_counter DROP COLUMN last_appended_at");

      withoutTables
          .withBean(DataSource.class, () -> dataSource)
          .run(context ->
              assertThat(refusals(context))
                  .anySatisfy(message ->
                      assertThat(message).contains("or not as clew's script creates them")));
    }

    @Test
    void the_tables_are_looked_for_under_the_prefix() {
      withTables
          .withPropertyValues(PREFIX + "public.mcp_")
          .run(context ->
              assertThat(refusals(context))
                  .anySatisfy(message ->
                      assertThat(message)
                          .contains("'public.mcp_event' and 'public.mcp_event_counter'")));
    }

    @Test
    void an_unsafe_prefix_fails_startup() {
      withTables
          .withPropertyValues(PREFIX + "clew_; DROP TABLE users")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessage(
                      "The event store's table prefix must be an identifier, optionally schema-qualified, but"
                          + " was 'clew_; DROP TABLE users'"));
    }

    @Test
    void the_store_is_created_after_the_database_is_initialized() {
      withTables.run(context -> {
        String[] initializers =
            context.getBeanNamesForType(DataSourceScriptDatabaseInitializer.class);
        assertThat(initializers).hasSize(1);
        assertThat(context.getBeanFactory().getBeanDefinition("clewEventStore").getDependsOn())
            .contains(initializers[0]);
      });
    }
  }

  /** What Boot's Hibernate support would create. */
  @Configuration(proxyBeanMethods = false)
  static class Jpa {

    @Bean
    EntityManagerFactory entityManagerFactory(DataSource dataSource) {
      return new HibernatePersistenceConfiguration("clew")
          .managedClass(Shipment.class)
          .property("jakarta.persistence.nonJtaDataSource", dataSource)
          .property("hibernate.hbm2ddl.auto", "create")
          .createEntityManagerFactory();
    }

    @Bean
    JpaTransactionManager transactionManager(EntityManagerFactory factory, DataSource dataSource) {
      JpaTransactionManager jpa = new JpaTransactionManager(factory);
      jpa.setJpaDialect(new HibernateJpaDialect());
      jpa.setDataSource(dataSource);
      return jpa;
    }
  }

  @Nested
  class In_use {

    private static Object removed(String id) {
      return ClewEventOccurrence.of(id, Instant.EPOCH, new Published.Removed(id));
    }

    private static Stream<String> stored(ApplicationContext context) {
      return context.getBean(EventStore.class).read("removed", "jdbc:0", null, 10).events().stream()
          .map(StoredEvent::eventId);
    }

    @Test
    void a_published_event_shares_the_fate_of_the_publishers_transaction() {
      withTables.run(context -> {
        TransactionTemplate transaction =
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

        transaction.executeWithoutResult(_ -> context.publishEvent(removed("kept")));
        transaction.executeWithoutResult(status -> {
          context.publishEvent(removed("undone"));
          status.setRollbackOnly();
        });
        context.publishEvent(removed("outside"));

        assertThat(stored(context)).containsExactly("kept", "outside");
      });
    }

    private static EntityManager entities(JpaTransactionManager jpa) {
      return Objects.requireNonNull(
          EntityManagerFactoryUtils.getTransactionalEntityManager(
              Objects.requireNonNull(jpa.getEntityManagerFactory())));
    }

    /** The append flushes the entity, while the first event is being written. */
    @Test
    void an_event_published_from_an_entity_callback_during_the_flush_is_stored_once() {
      withTables
          .withUserConfiguration(Jpa.class)
          .run(context -> {
            JpaTransactionManager jpa = context.getBean(JpaTransactionManager.class);
            TransactionTemplate transaction = new TransactionTemplate(jpa);
            transaction.executeWithoutResult(_ -> entities(jpa).persist(new Shipment("s")));

            transaction.executeWithoutResult(status -> {
              change(context, jpa, "undone");
              status.setRollbackOnly();
            });
            transaction.executeWithoutResult(_ -> change(context, jpa, "kept"));

            assertThat(stored(context)).containsExactly("kept", "kept from callback");
          });
    }

    private static void change(
        ApplicationContext context, JpaTransactionManager jpa, String state) {
      entities(jpa)
          .find(Shipment.class, "s")
          .change(state, changed -> context.publishEvent(removed(changed + " from callback")));
      context.publishEvent(removed(state));
    }

    /** The event ID is too long for its column. */
    @Test
    void an_event_the_database_refuses_fails_the_publishers_transaction() {
      withTables.run(context -> {
        TransactionTemplate transaction =
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        Object tooLong = removed("x".repeat(300));

        assertThatThrownBy(() ->
                transaction.executeWithoutResult(_ -> {
                  context.publishEvent(removed("before"));
                  context.publishEvent(tooLong);
                }))
            .hasMessageContaining("the database refused the events (SQLState 22001")
            .hasMessageNotContaining("xxx");
        assertThat(stored(context)).isEmpty();
      });
    }

    @Test
    void a_per_process_key_is_warned_about() {
      assertThat(
              LogCapture.capture(
                  ClewEventsAutoConfiguration.class,
                  Level.WARN,
                  () -> withTables.run(context -> assertThat(context).hasNotFailed())))
          .extracting(ILoggingEvent::getFormattedMessage)
          .singleElement()
          .asString()
          .startsWith("Event cursors are sealed with a per-process key");
    }
  }
}
