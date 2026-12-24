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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.redis.testcontainers.RedisContainer;
import io.nats.client.Connection;
import io.nats.client.JetStreamApiException;
import io.nats.client.Nats;
import io.nats.client.api.StreamConfiguration;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Phaser;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Two clew nodes in one JVM, on random ports, sharing one event store: PostgreSQL, Redis, Kafka or
 * NATS. Events are published, polled and streamed over HTTP, and each scenario starts its own
 * nodes. All scenarios share one log per store, so each client starts from the log's head.
 */
@Testcontainers
@Timeout(120)
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventMultiNodeIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private static final String HOST = "127.0.0.1";
  private static final String JDBC = "jdbc";
  private static final String REDIS = "redis";
  private static final String KAFKA = "kafka";
  private static final String NATS = "nats";

  private static final String SHARED_KEY = active(newKey());

  /** The most a request may take, which only a failing one does. */
  private static final Duration DEADLINE = Duration.ofSeconds(30);

  /** Warns of the JDK's own timer thread, which the NATS store's timeouts start and which stays. */
  private static final String TOMCATS_LEAK_CHECK =
      "org.apache.catalina.loader.WebappClassLoaderBase";

  private static final String BOB = "bob";
  private static final String ERROR = "error";
  private static final String NAME = "name";
  private static final String TOPIC = "clew.events." + EventMultiNodeApp.INCIDENT_OPENED;

  @Container
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
          .withInitScript("org/jwcarman/clew/event/jdbc/schema-postgresql.sql");

  @Container
  private static final RedisContainer REDIS_SERVER =
      new RedisContainer(DockerImageName.parse("redis:8-alpine"));

  @Container
  private static final KafkaContainer KAFKA_BROKER = new KafkaContainer("apache/kafka:4.4.0");

  @Container
  private static final GenericContainer<?> NATS_SERVER =
      new GenericContainer<>("nats:2.15.4").withCommand("-js").withExposedPorts(4222);

  private static Admin admin;

  private final List<Node> nodes = new ArrayList<>();

  /** Runs a scenario once over each store. */
  @Target(ElementType.METHOD)
  @Retention(RetentionPolicy.RUNTIME)
  @ParameterizedTest(name = "over {0}")
  @ValueSource(strings = {JDBC, REDIS, KAFKA, NATS})
  @interface OverEachStore {}

  /** The class each value of {@code clew.events.store} must choose. */
  private static final Map<String, String> STORE_CLASSES =
      Map.of(
          JDBC, "org.jwcarman.clew.event.jdbc.JdbcEventStore",
          REDIS, "org.jwcarman.clew.event.redis.RedisEventStore",
          KAFKA, "org.jwcarman.clew.event.kafka.KafkaEventStore",
          NATS, "org.jwcarman.clew.event.nats.NatsEventStore");

  /** A started node: its port and its application context. */
  private record Node(int port, ConfigurableApplicationContext context) {

    void close() {
      context.close();
    }
  }

  /**
   * Alice, who follows the payments team's incidents and may send each poll to another node. She
   * keeps only what a real client does: the cursor of her last poll, and what she was told.
   */
  private static final class Client {

    private final List<String> received = new ArrayList<>();
    private String cursor;
    private int gaps;

    private Client(String cursor) {
      this.cursor = cursor;
    }

    /** A client that starts from now, by a first poll of {@code node}. */
    static Client startingOn(Node node) {
      Client client = new Client(null);
      assertThat(client.poll(node)).isEmpty();
      return client;
    }

    /** Another client that goes on from where this one is now. */
    Client copy() {
      return new Client(cursor);
    }

    /** Polls once and returns the IDs of the incidents this poll gave. */
    List<String> poll(Node node) {
      JsonNode page = result(EventMultiNodeIT.poll(node, EventMultiNodeApp.ALICE, cursor));
      List<String> ids =
          page.required("events")
              .valueStream()
              .map(event -> event.required("data").required("id").stringValue())
              .toList();
      received.addAll(ids);
      cursor = page.required("cursor").stringValue();
      if (page.required("truncated").booleanValue()) {
        gaps++;
      }
      return ids;
    }
  }

  /** Alice's open {@code events/stream} for the payments team's incidents, on one node. */
  private static final class Push implements AutoCloseable {

    private final BufferedReader lines;

    /** The cursor of the last message, where a poll or another stream goes on. */
    private String cursor;

    /** Opens a stream that must go on from the cursor without a gap; null means from now. */
    Push(Node node, String cursor) {
      InputStream body =
          exchange(
              node,
              EventMultiNodeApp.ALICE,
              "events/stream",
              incidents(cursor),
              BodyHandlers.ofInputStream());
      lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
      boolean truncated = next("active").required("truncated").booleanValue();
      if (truncated) {
        // Nobody else can, and the HTTP client would wait for the open answer when it closes.
        close();
      }
      assertThat(truncated).as("truncated").isFalse();
    }

    /** Waits for the next incident and returns its ID. */
    String next() {
      return next("event").required("data").required("id").stringValue();
    }

    List<String> next(int count) {
      return IntStream.range(0, count).mapToObj(_ -> next()).toList();
    }

    /**
     * Returns the next message's params, which must be of this kind; heartbeats are passed over.
     */
    private JsonNode next(String kind) {
      JsonNode message = read();
      while (method(message).equals("heartbeat")) {
        message = read();
      }
      assertThat(method(message)).as(message.toString()).isEqualTo(kind);
      JsonNode params = message.required("params");
      cursor = params.required("cursor").stringValue();
      return params;
    }

    private static String method(JsonNode message) {
      return message.path("method").asString("").replace("notifications/events/", "");
    }

    private JsonNode read() {
      try {
        String line = lines.readLine();
        while (line != null && !line.startsWith("data:") && !line.startsWith("{")) {
          line = lines.readLine();
        }
        assertThat(line).as("a message before the end of the stream").isNotNull();
        return JSON.readTree(line.startsWith("data:") ? line.substring(5) : line);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    /** Leaves, as a client does that loses its connection. */
    @Override
    public void close() {
      try {
        lines.close();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  @BeforeAll
  static void prepare() {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
    admin =
        Admin.create(
            Map.of(
                CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, KAFKA_BROKER.getBootstrapServers()));
    NewTopic topic = new NewTopic(TOPIC, Optional.of(1), Optional.empty());
    join(
        admin
            .createTopics(List.of(topic.configs(Map.of("message.timestamp.type", "LogAppendTime"))))
            .all());
  }

  @AfterAll
  static void release() {
    admin.close();
    HTTP.close();
    SLF4JBridgeHandler.uninstall();
  }

  /** Closes every node, even when one fails to close, then rethrows the first failure. */
  @AfterEach
  void stopNodes() {
    RuntimeException failure = null;
    for (Node node : nodes) {
      try {
        node.close();
      } catch (RuntimeException e) {
        if (failure == null) {
          failure = e;
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    nodes.clear();
    if (failure != null) {
      throw failure;
    }
  }

  private static String newKey() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  private static String active(String key) {
    return "clew.encryption.active-key=" + key;
  }

  private static String previous(String key) {
    return "clew.encryption.previous-keys[0]=" + key;
  }

  /** The PostgreSQL URL, reached at {@link #HOST}. */
  private static String jdbcUrl() {
    return POSTGRES.getJdbcUrl().replace("//" + POSTGRES.getHost() + ":", "//" + HOST + ":");
  }

  /**
   * Starts a node that keeps its events in {@code store}, with the given encryption keys and other
   * properties. Every node can reach the other backends too, so this checks that it did get the
   * store it was to have.
   */
  private Node start(String store, String... more) {
    List<String> properties =
        new ArrayList<>(
            List.of(
                "spring.main.banner-mode=off",
                "spring.main.log-startup-info=false",
                "server.address=" + HOST,
                "server.port=0",
                "clew.events.enabled=true",
                "clew.events.push.read-interval=50ms",
                "clew.events.store=" + store,
                "spring.data.redis.host=" + HOST,
                "spring.data.redis.port=" + REDIS_SERVER.getMappedPort(6379),
                "spring.datasource.url=" + jdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword(),
                "spring.kafka.bootstrap-servers=" + KAFKA_BROKER.getBootstrapServers()));
    properties.addAll(List.of(more));
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(sources(store))
            .web(WebApplicationType.SERVLET)
            .properties(properties.toArray(String[]::new))
            .run();
    Node node = new Node(((WebServerApplicationContext) context).getWebServer().getPort(), context);
    nodes.add(node);
    assertThat(context.getBean(EventStore.class).getClass().getName())
        .isEqualTo(STORE_CLASSES.get(store));
    return node;
  }

  private static Class<?>[] sources(String store) {
    return store.equals(NATS)
        ? new Class<?>[] {EventMultiNodeApp.class, NatsNode.class}
        : new Class<?>[] {EventMultiNodeApp.class};
  }

  /**
   * What a node over NATS adds to the application: a connection, which creates the stream unless it
   * is there. It has no annotation, so that the application's scan does not find it for the others.
   */
  static class NatsNode {

    @Bean
    Connection natsConnection() throws IOException, InterruptedException, JetStreamApiException {
      Connection connection =
          Nats.connect("nats://" + NATS_SERVER.getHost() + ":" + NATS_SERVER.getMappedPort(4222));
      connection
          .jetStreamManagement()
          .addStream(
              StreamConfiguration.builder()
                  .name("incidents")
                  .subjects(TOPIC)
                  .allowDirect(true)
                  .build());
      return connection;
    }
  }

  /**
   * Sends one JSON-RPC request from {@code user} to {@code node} and returns the whole answer. The
   * {@code Mcp-Name} header is the params' {@code name}, if there is one.
   */
  private static JsonNode send(Node node, String user, String method, ObjectNode params) {
    return JSON.readTree(exchange(node, user, method, params, BodyHandlers.ofString()));
  }

  private static <T> T exchange(
      Node node, String user, String method, ObjectNode params, BodyHandler<T> handler) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.putObject("io.modelcontextprotocol/clientCapabilities");
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", params);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + node.port() + "/mcp"))
            .timeout(DEADLINE)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .header(EventMultiNodeApp.USER_HEADER, user)
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (params.has(NAME)) {
      request.header("Mcp-Name", params.required(NAME).stringValue());
    }
    try {
      return HTTP.send(request.build(), handler).body();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static JsonNode result(JsonNode answer) {
    assertThat(answer.has(ERROR)).as(answer.toString()).isFalse();
    return answer.required("result");
  }

  /** Publishes an incident of the payments team with the node's own tool. */
  private static void publish(Node node, String id) {
    ObjectNode params = JSON.createObjectNode();
    params.put(NAME, "publish");
    params.putObject("arguments").put("id", id).put("team", EventMultiNodeApp.PAYMENTS);
    JsonNode result = result(send(node, EventMultiNodeApp.ALICE, "tools/call", params));
    assertThat(result.path("isError").asBoolean(false)).as(result.toString()).isFalse();
  }

  /** One {@code events/poll} for the payments team's incidents; a null cursor means from now. */
  private static JsonNode poll(Node node, String user, String cursor) {
    return send(node, user, "events/poll", incidents(cursor));
  }

  private static ObjectNode incidents(String cursor) {
    ObjectNode params = JSON.createObjectNode();
    params.put(NAME, EventMultiNodeApp.INCIDENT_OPENED);
    params.putObject("arguments").put("team", EventMultiNodeApp.PAYMENTS);
    params.put("cursor", cursor);
    return params;
  }

  /** Drops every event through one node; for Kafka, as the topic's own retention would. */
  private static void trimAll(String store, Node node) {
    if (store.equals(KAFKA)) {
      // -1 is the end of the log.
      join(
          admin
              .deleteRecords(Map.of(new TopicPartition(TOPIC, 0), RecordsToDelete.beforeOffset(-1)))
              .all());
    } else {
      node.context()
          .getBean(EventStore.class)
          .trim(EventMultiNodeApp.INCIDENT_OPENED, Instant.now().plus(DEADLINE));
    }
  }

  private static void join(KafkaFuture<Void> answer) {
    answer.toCompletionStage().toCompletableFuture().join();
  }

  /**
   * Runs each work on a thread of its own, {@code rounds} times, and returns once all are done. No
   * work starts a round before every work has finished the one before. When a work fails, the
   * others stop before their next round, so that what is thrown is that failure and not one it led
   * to.
   */
  private static void inStep(int rounds, IntConsumer... works) {
    Phaser start = new Phaser(works.length);
    CompletableFuture.allOf(
            Stream.of(works)
                .map(work ->
                    CompletableFuture.runAsync(
                        () -> runInStep(rounds, work, start),
                        task -> Thread.ofVirtual().start(task)))
                .toArray(CompletableFuture[]::new))
        .join();
  }

  private static void runInStep(int rounds, IntConsumer work, Phaser start) {
    boolean finished = false;
    try {
      for (int round = 0; round < rounds; round++) {
        if (start.arriveAndAwaitAdvance() < 0) {
          return;
        }
        work.accept(round);
      }
      finished = true;
    } finally {
      if (!finished) {
        start.forceTermination();
      }
    }
  }

  @Nested
  class Delivery {

    @OverEachStore
    void publish_on_one_node_poll_on_the_other_with_its_cursor(String store) {
      Node a = start(store, SHARED_KEY);
      Node b = start(store, SHARED_KEY);
      Client client = Client.startingOn(a);

      publish(a, "INC-1");
      assertThat(client.poll(b)).containsExactly("INC-1");
      publish(b, "INC-2");
      assertThat(client.poll(a)).containsExactly("INC-2");

      assertThat(client.poll(b)).isEmpty();
      assertThat(client.gaps).isZero();
    }

    /**
     * In every round both nodes publish at once, while the client polls one node after the other. A
     * poll must give every event of the earlier rounds, on either node, and may give those of its
     * own round; so the client gets events while the nodes still publish. All the events fit in the
     * 100 that a poll returns by default.
     */
    @OverEachStore
    void events_published_on_both_nodes_at_once_arrive_once_and_in_one_order(String store) {
      int rounds = 40;
      Node a = start(store, SHARED_KEY);
      Node b = start(store, SHARED_KEY);
      Client client = Client.startingOn(a);
      Client laterOnA = client.copy();
      Client laterOnB = client.copy();

      inStep(
          rounds,
          round -> publish(a, "a-" + round),
          round -> publish(b, "b-" + round),
          round -> {
            for (Node node : List.of(a, b)) {
              client.poll(node);
              assertThat(client.received).hasSizeBetween(2 * round, 2 * round + 2);
            }
          });
      client.poll(a);
      client.poll(b);

      assertThat(client.received).hasSize(2 * rounds);
      assertThat(client.received)
          .filteredOn(id -> id.startsWith("a-"))
          .containsExactlyElementsOf(ids("a-", rounds));
      assertThat(client.received)
          .filteredOn(id -> id.startsWith("b-"))
          .containsExactlyElementsOf(ids("b-", rounds));
      assertThat(client.gaps).isZero();
      assertThat(laterOnA.poll(a)).isEqualTo(client.received);
      assertThat(laterOnB.poll(b)).isEqualTo(client.received);
    }

    private static List<String> ids(String prefix, int count) {
      return IntStream.range(0, count).mapToObj(i -> prefix + i).toList();
    }

    /** The store plays no part in this. */
    @Test
    void both_nodes_list_the_event_and_refuse_the_same_caller() {
      Node a = start(REDIS, SHARED_KEY);
      Node b = start(REDIS, SHARED_KEY);

      assertThat(List.of(a, b))
          .allSatisfy(node -> {
            JsonNode listed = result(send(node, BOB, "events/list", JSON.createObjectNode()));
            JsonNode refused = poll(node, BOB, null);

            assertThat(listed.at("/events/0/name").stringValue())
                .isEqualTo(EventMultiNodeApp.INCIDENT_OPENED);
            assertThat(refused.at("/error/code").intValue()).isEqualTo(ErrorCodes.EVENT_FORBIDDEN);
          });
    }
  }

  @Nested
  class Streams {

    @OverEachStore
    void an_event_published_on_one_node_reaches_a_stream_on_the_other(String store) {
      Node a = start(store, SHARED_KEY);
      Node b = start(store, SHARED_KEY);
      try (Push onA = new Push(a, null);
          Push onB = new Push(b, null)) {

        publish(a, "INC-1");
        assertThat(onB.next()).isEqualTo("INC-1");
        assertThat(onA.next()).isEqualTo("INC-1");

        publish(b, "INC-2");
        assertThat(onA.next()).isEqualTo("INC-2");
        assertThat(onB.next()).isEqualTo("INC-2");
      }
    }

    /** These stores tell of an append themselves: the next check comes after the test's timeout. */
    @ParameterizedTest(name = "over {0}")
    @ValueSource(strings = {REDIS, NATS})
    void an_event_does_not_wait_for_the_next_check(String store) {
      String rarely = "clew.events.push.read-interval=10m";
      Node a = start(store, SHARED_KEY, rarely);
      Node b = start(store, SHARED_KEY, rarely);
      try (Push onA = new Push(a, null)) {
        publishUntilTold(b, onA);

        publish(b, "at once");
        assertThat(onA.next()).isEqualTo("at once");
      }
    }

    /**
     * Publishes until the stream gets an event, and reads all of them. Its node subscribes once the
     * stream is open, and is not told of what came before that.
     */
    private static void publishUntilTold(Node node, Push stream) {
      CompletableFuture<String> first =
          CompletableFuture.supplyAsync(stream::next, task -> Thread.ofVirtual().start(task));
      int published = 0;
      while (!first.isDone()) {
        publish(node, "INC-" + published);
        published++;
      }
      assertThat(first.join()).isEqualTo("INC-0");
      assertThat(stream.next(published - 1)).hasSize(published - 1);
    }

    /** The streams end before the store, and the store before its client. */
    @ParameterizedTest(name = "over {0}")
    @ValueSource(strings = {REDIS, NATS})
    void a_node_that_is_told_of_events_stops_cleanly_with_an_open_stream(String store) {
      Node node = start(store, SHARED_KEY, "clew.events.push.read-interval=10m");
      Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      try (Push stream = new Push(node, null)) {
        publishUntilTold(node, stream);
        logs.start();
        root.addAppender(logs);
        long start = System.nanoTime();

        node.close();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
      } finally {
        root.detachAppender(logs);
      }
      assertThat(logs.list)
          .extracting(ILoggingEvent::getLoggerName, ILoggingEvent::getFormattedMessage)
          .filteredOn(line -> !line.toList().getFirst().equals(TOMCATS_LEAK_CHECK))
          .isEmpty();
      assertThat(Thread.getAllStackTraces().keySet())
          .extracting(Thread::getName)
          .noneMatch(name -> name.startsWith("lettuce-") || name.startsWith("nats"));
    }

    @OverEachStore
    void a_stream_resumes_on_the_other_node_and_misses_nothing(String store) {
      Node a = start(store, SHARED_KEY);
      Node b = start(store, SHARED_KEY);
      String cursor;
      try (Push first = new Push(a, null)) {
        publish(b, "seen");
        assertThat(first.next()).isEqualTo("seen");
        cursor = first.cursor;
      }
      publish(a, "missed-1");
      publish(b, "missed-2");

      try (Push resumed = new Push(b, cursor)) {
        assertThat(resumed.next(2)).containsExactly("missed-1", "missed-2");
        publish(a, "new");
        assertThat(resumed.next()).isEqualTo("new");
      }
    }

    /**
     * The topic ends with a record that is no event when the node reads it. The node's memory goes
     * on after it: the client that comes back gets both events, which the topic no longer has.
     */
    @Test
    void a_record_in_kafka_that_is_no_event_does_not_break_the_nodes_memory() {
      Node node = start(KAFKA, SHARED_KEY);
      Logger kafka = (Logger) LoggerFactory.getLogger(STORE_CLASSES.get(KAFKA));
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      logs.start();
      kafka.addAppender(logs);
      try (Push staying = new Push(node, null)) {
        String start = staying.cursor;
        publish(node, "before");
        assertThat(staying.next()).isEqualTo("before");

        appendNoEvent();
        await()
            .atMost(DEADLINE)
            .until(() ->
                List.copyOf(logs.list).stream()
                    .anyMatch(line -> line.getFormattedMessage().contains("skipped records")));
        publish(node, "after");
        assertThat(staying.next()).isEqualTo("after");
        trimAll(KAFKA, node);

        // Opening it fails if it is told of a gap, as it would be by the store.
        try (Push back = new Push(node, start)) {
          assertThat(back.next(2)).containsExactly("before", "after");
        }
      } finally {
        kafka.detachAppender(logs);
      }
    }

    private static void appendNoEvent() {
      Map<String, Object> settings =
          Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, KAFKA_BROKER.getBootstrapServers());
      try (Producer<String, String> producer =
          new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer())) {
        producer.send(new ProducerRecord<>(TOPIC, "x", "no event"));
        producer.flush();
      }
    }

    @OverEachStore
    void a_client_switches_between_poll_and_push(String store) {
      Node a = start(store, SHARED_KEY);
      Node b = start(store, SHARED_KEY);
      Client client = Client.startingOn(a);
      publish(a, "INC-1");

      try (Push push = new Push(b, client.cursor)) {
        assertThat(push.next()).isEqualTo("INC-1");
        client.cursor = push.cursor;
      }
      publish(b, "INC-2");
      assertThat(client.poll(a)).containsExactly("INC-2");
      assertThat(client.gaps).isZero();

      try (Push push = new Push(a, client.cursor)) {
        publish(b, "INC-3");
        assertThat(push.next()).isEqualTo("INC-3");
      }
    }

    /** Both nodes publish at once while a stream is open on each. */
    @OverEachStore
    void streams_on_both_nodes_get_every_event_once_and_in_the_order_of_a_poll(String store) {
      int rounds = 40;
      Node a = start(store, SHARED_KEY);
      Node b = start(store, SHARED_KEY);
      Client client = Client.startingOn(a);
      try (Push onA = new Push(a, null);
          Push onB = new Push(b, null)) {

        inStep(rounds, round -> publish(a, "a-" + round), round -> publish(b, "b-" + round));

        List<String> polled = client.poll(a);
        assertThat(polled).hasSize(2 * rounds).doesNotHaveDuplicates();
        assertThat(onA.next(2 * rounds)).isEqualTo(polled);
        assertThat(onB.next(2 * rounds)).isEqualTo(polled);
      }
    }
  }

  @Nested
  class Trimming {

    /** Both nodes drop every event at once; one more is then published. */
    @OverEachStore
    void a_client_that_is_behind_when_both_nodes_trim_is_told_once(String store) {
      Node a = start(store, SHARED_KEY);
      Node b = start(store, SHARED_KEY);
      Client behind = Client.startingOn(a);
      Client current = behind.copy();
      for (int i = 0; i < 10; i++) {
        publish(a, "a-" + i);
        publish(b, "b-" + i);
      }
      assertThat(current.poll(b)).hasSize(20);

      inStep(1, _ -> trimAll(store, a), _ -> trimAll(store, b));
      publish(a, "kept");

      assertThat(behind.poll(b)).containsExactly("kept");
      assertThat(behind.gaps).isEqualTo(1);
      assertThat(behind.poll(a)).isEmpty();
      assertThat(behind.poll(b)).isEmpty();
      assertThat(behind.gaps).isEqualTo(1);
      assertThat(current.poll(b)).containsExactly("kept");
      assertThat(current.gaps).isZero();
    }
  }

  @Nested
  class Keys {

    @OverEachStore
    void a_cursor_survives_a_node_restart_with_a_configured_key(String store) {
      Node node = start(store, SHARED_KEY);
      Client client = Client.startingOn(node);
      publish(node, "before");
      node.close();

      Node restarted = start(store, SHARED_KEY);
      publish(restarted, "after");

      assertThat(client.poll(restarted)).containsExactly("before", "after");
      assertThat(client.gaps).isZero();
    }

    /**
     * Each node seals with a random key of its own, so only the node that sealed a cursor opens it.
     */
    @OverEachStore
    void without_a_shared_key_the_other_node_reports_truncated(String store) {
      Node a = start(store);
      Node b = start(store);
      Client moved = Client.startingOn(a);
      Client stayed = moved.copy();
      publish(a, "missed");

      assertThat(moved.poll(b)).isEmpty();
      assertThat(moved.gaps).isEqualTo(1);
      assertThat(stayed.poll(a)).containsExactly("missed");
      assertThat(stayed.gaps).isZero();

      publish(a, "seen");
      assertThat(moved.poll(b)).containsExactly("seen");
      assertThat(moved.gaps).isEqualTo(1);
    }

    /**
     * The two rollouts of docs/guides/elicitation.md, one node at a time: the new key is accepted
     * everywhere before any node seals with it. Keys work alike over every store, so one is enough.
     */
    @Test
    void a_cursor_from_before_a_key_rotation_works_on_both_nodes_at_every_step() {
      String oldKey = newKey();
      String newKey = newKey();
      String[] accepting = {active(oldKey), previous(newKey)};
      String[] rotated = {active(newKey), previous(oldKey)};
      Node a = start(REDIS, active(oldKey));
      Node b = start(REDIS, active(oldKey));
      Client follower = Client.startingOn(a);
      Rotation rotation = new Rotation(follower.copy(), follower);

      rotation.check(a, b);
      for (String[] keys : List.of(accepting, rotated)) {
        a.close();
        a = start(REDIS, keys);
        rotation.check(a, b);
        b.close();
        b = start(REDIS, keys);
        rotation.check(a, b);
      }
    }

    /**
     * What must hold at every step.
     *
     * @param before a client that has not polled since before the rotation
     * @param follower a client that goes on polling, so its cursors come from both nodes
     */
    private record Rotation(Client before, Client follower) {

      void check(Node a, Node b) {
        publish(a, "INC-" + follower.received.size());

        // Each node opens a cursor that the other has just sealed.
        assertThat(follower.poll(b)).hasSize(1);
        assertThat(follower.poll(a)).isEmpty();
        assertThat(follower.poll(b)).isEmpty();
        assertThat(follower.poll(a)).isEmpty();
        assertThat(follower.gaps).isZero();
        assertThat(List.of(a, b))
            .allSatisfy(node -> {
              Client late = before.copy();
              assertThat(late.poll(node)).isEqualTo(follower.received);
              assertThat(late.gaps).isZero();
            });
      }
    }
  }
}
