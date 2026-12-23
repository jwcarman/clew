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
package org.jwcarman.clew.event.nats;

import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.JetStream;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamManagement;
import io.nats.client.JetStreamOptions;
import io.nats.client.Message;
import io.nats.client.PurgeOptions;
import io.nats.client.Subscription;
import io.nats.client.api.PublishAck;
import io.nats.client.api.StreamState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.ClewBeta;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An {@link EventStore} in NATS JetStream, which needs NATS 2.11 or later. The events of one name
 * are the messages of one stream, whose only subject is {@code <prefix><name>} and which has {@code
 * allow_direct}. The application creates the streams, with names of its choice, and {@link
 * NatsStreamCheck} checks them. A message is {@code
 * {"id":"<id>","occurredAt":"<time>","data":<payload>}}.
 *
 * <p>A position is {@code nats:} and the stream sequence of an event, and the append time is the
 * message's timestamp, which the server sets.
 *
 * <p>Only clew may write to the streams. A read skips a message that is not in that format, and
 * logs one warning, because it is no event, and failing would stop every reader there.
 *
 * <p>An event is stored at once and never joins the caller's transaction.
 *
 * <p>An append then publishes one empty message for each event name, on the subject {@code
 * _clew.appended.<prefix><name>}, and a store with a {@linkplain #subscribe subscription} listens
 * there. That needs the right to publish and to subscribe to {@code _clew.appended.>}. Without it
 * events are stored and read as ever and nobody is told, and the NATS client reports each append to
 * its {@code ErrorListener}, which logs it.
 *
 * <p>In a cluster, any server that holds a copy of the stream may answer a read, and its copy may
 * be a moment behind. Where an answer stops short or leaves a sequence out, the store asks the
 * stream's leader before it takes an event for dropped.
 *
 * <p><strong>What can go wrong.</strong>
 *
 * <ul>
 *   <li>clew's bridge appends after the transaction has committed. The events are lost if the
 *       process ends before that, and lost, and logged, if NATS fails just then.
 *   <li>By default a server confirms an event before it has forced it to disk. With one replica, a
 *       server that loses power may lose the newest events, and later ones take their positions. A
 *       client that has read past those is not told. Use three replicas, or set the server's {@code
 *       sync_interval} to {@code always}.
 *   <li>A stream that is deleted and created again starts its positions again. A client whose
 *       position is past the new head is told that it missed events; any other client is not.
 *   <li>Append times come from the clock of the stream's leader. They may step back when another
 *       server with a slower clock takes over, and a read or trim by time is then only as exact as
 *       that.
 * </ul>
 */
@ClewBeta
public final class NatsEventStore implements EventStore {

  private static final Logger LOG = LoggerFactory.getLogger(NatsEventStore.class);

  /** What a position starts with, so that no other store's is taken for one of this store's. */
  private static final String PREFIX = "nats:";

  /** Past every stream's end: what a position that this store did not make is read as. */
  private static final long LOST = Long.MAX_VALUE;

  /** NATS sends a batch without waiting for its reader, so this bounds what may pile up here. */
  private static final int BATCH_BYTES = 8 * 1024 * 1024;

  /** The server counts time in nanoseconds from 1970, in 64 bits, which end in 2262. */
  private static final Instant LATEST = Instant.parse("2262-01-01T00:00:00Z");

  /** What {@link #value} writes. The payload is kept as it is, character for character. */
  private static final Pattern VALUE =
      Pattern.compile(
          "\\{\"id\":(\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\"),\"occurredAt\":\"([^\"]+)\",\"data\":(.+)}",
          Pattern.DOTALL);

  /**
   * What the subject of a hint starts with; the stream's subject follows. It is not the stream's
   * own, whose subscribers get a message before the replicas have stored it, and whole.
   */
  private static final String APPENDED = "_clew.appended.";

  private static final int END_OF_BATCH = 204;
  private static final int NOT_FOUND = 404;

  /** What JetStream calls it when a stream has no such message; no such stream has its own code. */
  private static final int NO_MESSAGE_FOUND = 10037;

  private static final JsonMapper JSON = new JsonMapper();

  private final Connection connection;
  private final JetStream jetStream;
  private final JetStreamManagement management;
  private final String apiPrefix;
  private final Duration timeout;
  private final NatsStreams streams;

  /** The name of each event's stream, once found. A failure forgets it. */
  private final Map<String, String> found = new ConcurrentHashMap<>();

  /**
   * Creates a store.
   *
   * @param connection the connection to NATS; the caller closes it, after the store's last use
   * @param options how to reach JetStream; {@link JetStreamOptions#defaultOptions()} unless it has
   *     a domain or prefix, or the time to wait for an answer is not to be the connection's
   * @param subjectPrefix what the subject of every stream starts with
   */
  public NatsEventStore(Connection connection, JetStreamOptions options, String subjectPrefix) {
    this.connection = Objects.requireNonNull(connection, "connection");
    Objects.requireNonNull(options, "options");
    Objects.requireNonNull(subjectPrefix, "subjectPrefix");
    this.timeout =
        Objects.requireNonNullElseGet(
            options.getRequestTimeout(), connection.getOptions()::getConnectionTimeout);
    JetStreamOptions timed = JetStreamOptions.builder(options).requestTimeout(timeout).build();
    this.apiPrefix = timed.getPrefix();
    try {
      this.jetStream = connection.jetStream(timed);
      this.management = connection.jetStreamManagement(timed);
    } catch (IOException e) {
      throw new IllegalStateException("NATS JetStream cannot be used: " + e.getMessage(), e);
    }
    this.streams = new NatsStreams(management, subjectPrefix);
  }

  /**
   * {@inheritDoc}
   *
   * <p>This waits until the stream's leader, and with replicas a majority of them, has every event.
   * If NATS does not answer in time, it fails, though an event may then have been stored.
   */
  @Override
  public void append(List<NewEvent> events) {
    events.stream().map(NewEvent::name).distinct().forEach(name -> call(name, stream -> stream));
    List<CompletableFuture<PublishAck>> sent =
        events.stream()
            .map(event -> jetStream.publishAsync(streams.subject(event.name()), value(event)))
            .toList();
    for (int i = 0; i < sent.size(); i++) {
      String name = events.get(i).name();
      try {
        // jnats would wait for its own clean-up, which is every five seconds by default.
        sent.get(i).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).join();
      } catch (CompletionException e) {
        found.remove(name);
        throw failed(name, reason(e.getCause()));
      }
    }
    events.stream().map(NewEvent::name).distinct().forEach(this::tellOfAppend);
  }

  private void tellOfAppend(String name) {
    try {
      connection.publish(APPENDED + streams.subject(name), new byte[0]);
    } catch (RuntimeException e) {
      // As when the connection is closed, or reconnecting with a full buffer. The events are stored,
      // and whoever published them must not be told otherwise.
      LOG.debug("Event '{}': the append could not be told to other nodes", name, e);
    }
  }

  /**
   * {@inheritDoc}
   *
   * <p>After the connection was lost, the NATS client subscribes again by itself. A user without
   * the right to subscribe is not told of anything, and this does not fail.
   */
  @Override
  public EventSubscription subscribe(String name, Runnable onAppend) {
    Dispatcher dispatcher = connection.createDispatcher(_ -> onAppend.run());
    dispatcher.subscribe(APPENDED + streams.subject(name));
    return () -> {
      // The dispatcher also ends with its connection.
      if (dispatcher.isActive()) {
        connection.closeDispatcher(dispatcher);
      }
    };
  }

  /** What went wrong with a publish: jnats wraps it, and a timeout has no message. */
  private Throwable reason(Throwable failure) {
    if (failure instanceof TimeoutException) {
      return new IOException(noAnswer(), failure);
    }
    return Objects.requireNonNullElse(failure.getCause(), failure);
  }

  private String noAnswer() {
    return "no answer within " + timeout;
  }

  private static byte[] value(NewEvent event) {
    return ("{\"id\":"
            + JSON.writeValueAsString(event.eventId())
            + ",\"occurredAt\":\""
            + event.occurredAt()
            + "\",\"data\":"
            + event.json()
            + "}")
        .getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public String head(String name) {
    return call(name, stream -> format(state(stream).getLastSequence()));
  }

  @Override
  public EventRead read(String name, String after, Instant notBefore, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be at least 1, not " + limit);
    }
    return call(name, stream -> read(name, stream, parse(after), notBefore, limit));
  }

  /**
   * Reads the stream as its leader says it is when this is called. Its sequences have no gaps but
   * those of messages that somebody deleted.
   */
  private EventRead read(String name, String stream, long after, Instant notBefore, int limit)
      throws IOException, JetStreamApiException, InterruptedException {
    StreamState state = state(stream);
    long last = state.getLastSequence();
    if (after > last) {
      return new EventRead(List.of(), format(last), true, true);
    }
    long next = Math.max(after + 1, state.getFirstSequence());
    if (notBefore != null && next <= last) {
      next = Math.clamp(firstSince(stream, notBefore, last), next, last + 1);
    }
    boolean missed = next > after + 1;
    List<StoredEvent> events = new ArrayList<>();
    List<Long> foreign = new ArrayList<>();
    while (events.size() < limit && next <= last) {
      List<Stored> held = held(stream, next, Math.min(limit - events.size(), last - next + 1));
      if (held.isEmpty()) {
        // The rest is deleted. After an event, that is for the next read to say.
        if (events.isEmpty()) {
          missed = true;
          next = last + 1;
        }
        break;
      }
      missed |= held.getFirst().sequence() > next;
      for (Stored stored : held) {
        event(stored).ifPresentOrElse(events::add, () -> foreign.add(stored.sequence()));
      }
      next = held.getLast().sequence() + 1;
    }
    if (!foreign.isEmpty()) {
      LOG.warn(
          "Event '{}': skipped {} messages in NATS stream '{}' that clew did not write, the first at"
              + " sequence {}; only clew may write to it",
          name,
          foreign.size(),
          stream,
          foreign.getFirst());
    }
    return new EventRead(
        events,
        events.isEmpty() ? format(next - 1) : events.getLast().position(),
        missed,
        next > last);
  }

  /** The next messages from a sequence on: at least one, unless the stream has no more. */
  private List<Stored> held(String stream, long from, long wanted)
      throws IOException, InterruptedException {
    List<Stored> run = run(stream, from, wanted);
    return run.isEmpty()
        ? fromLeader(stream, "\"seq\":" + from).map(List::of).orElse(List.of())
        : run;
  }

  /**
   * The messages from a sequence on, as far as one answer has them without a gap. There may be
   * fewer than wanted, or none: the server that answers may be behind the leader, the messages may
   * be large, and one may be lost on the way.
   */
  private List<Stored> run(String stream, long from, long wanted)
      throws IOException, InterruptedException {
    String inbox = connection.createInbox();
    Subscription answers = connection.subscribe(inbox);
    try {
      connection.publish(
          apiPrefix + "DIRECT.GET." + stream,
          inbox,
          "{\"seq\":%d,\"batch\":%d,\"max_bytes\":%d,\"next_by_subj\":\">\"}"
              .formatted(from, wanted, BATCH_BYTES)
              .getBytes(StandardCharsets.UTF_8));
      List<Stored> run = new ArrayList<>();
      while (true) {
        Message answer = answers.nextMessage(timeout);
        if (answer == null || answer.isStatusMessage()) {
          check(answer, run);
          return run;
        }
        long sequence = Long.parseLong(answer.getHeaders().getFirst("Nats-Sequence"));
        if (sequence != from + run.size()) {
          return run;
        }
        run.add(
            new Stored(
                sequence,
                Instant.parse(answer.getHeaders().getFirst("Nats-Time-Stamp")),
                new String(answer.getData(), StandardCharsets.UTF_8)));
      }
    } finally {
      if (answers.isActive()) {
        answers.unsubscribe();
      }
    }
  }

  /** Fails if a batch ended in another way than it should, unless some of it has come. */
  private void check(Message end, List<Stored> run) throws IOException {
    if (!run.isEmpty()) {
      return;
    }
    if (end == null) {
      throw new IOException(noAnswer());
    }
    int code = end.getStatus().getCode();
    if (code != END_OF_BATCH && code != NOT_FOUND) {
      throw new IOException(end.getStatus().getMessageWithCode());
    }
  }

  /** The sequence of the first message stored at or after a time, or the one after the last. */
  private long firstSince(String stream, Instant time, long last)
      throws IOException, InterruptedException {
    Instant asked = time.isBefore(Instant.EPOCH) ? Instant.EPOCH : time;
    return fromLeader(stream, "\"start_time\":\"" + (asked.isAfter(LATEST) ? LATEST : asked) + "\"")
        .map(Stored::sequence)
        .orElse(last + 1);
  }

  /**
   * The first message from a sequence or time on, or empty if there is none. Only the stream's
   * leader answers this, which has every message. jnats would ask any server that has a copy.
   */
  private Optional<Stored> fromLeader(String stream, String from)
      throws IOException, InterruptedException {
    Message answer =
        connection.request(
            apiPrefix + "STREAM.MSG.GET." + stream,
            ("{" + from + ",\"next_by_subj\":\">\"}").getBytes(StandardCharsets.UTF_8),
            timeout);
    if (answer == null) {
      throw new IOException(noAnswer());
    }
    if (answer.isStatusMessage()) {
      throw new IOException(answer.getStatus().getMessageWithCode());
    }
    JsonNode body = JSON.readTree(answer.getData());
    JsonNode error = body.path("error");
    if (error.path("err_code").asInt(0) == NO_MESSAGE_FOUND) {
      return Optional.empty();
    }
    if (!error.isMissingNode()) {
      throw new IOException(error.path("description").asString());
    }
    JsonNode message = body.path("message");
    return Optional.of(
        new Stored(
            message.path("seq").asLong(),
            Instant.parse(message.path("time").asString()),
            // NATS leaves this out of a message that is empty.
            new String(
                Base64.getDecoder().decode(message.path("data").asString("")),
                StandardCharsets.UTF_8)));
  }

  /** {@inheritDoc} It purges the stream up to the first message that may stay. */
  @Override
  public void trim(String name, Instant appendedBefore) {
    call(
        name,
        stream -> {
          StreamState state = state(stream);
          if (state.getMsgCount() == 0) {
            return false;
          }
          long kept = firstSince(stream, appendedBefore, state.getLastSequence());
          return kept > state.getFirstSequence()
              && management
                  .purgeStream(stream, PurgeOptions.builder().sequence(kept).build())
                  .isSuccess();
        });
  }

  private StreamState state(String stream) throws IOException, JetStreamApiException {
    return management.getStreamInfo(stream).getStreamState();
  }

  private static String format(long sequence) {
    return PREFIX + sequence;
  }

  /** The sequence a position stands for, or {@link #LOST}. */
  private static long parse(String position) {
    if (!position.startsWith(PREFIX)) {
      return LOST;
    }
    try {
      long sequence = Long.parseLong(position.substring(PREFIX.length()));
      return sequence < 0 ? LOST : sequence;
    } catch (NumberFormatException _) {
      return LOST;
    }
  }

  /** The event in a message, or empty if clew did not write it. */
  private static Optional<StoredEvent> event(Stored stored) {
    Matcher value = VALUE.matcher(stored.text());
    if (value.matches()) {
      try {
        return Optional.of(
            new StoredEvent(
                format(stored.sequence()),
                JSON.readValue(value.group(1), String.class),
                Instant.parse(value.group(2)),
                stored.time(),
                value.group(3)));
      } catch (DateTimeException | JacksonException _) {
        // Its message would quote the stored message.
      }
    }
    return Optional.empty();
  }

  /** A message of a stream. */
  private record Stored(long sequence, Instant time, String text) {}

  @FunctionalInterface
  private interface Call<T> {
    T on(String stream) throws IOException, JetStreamApiException, InterruptedException;
  }

  /** Does something with an event's stream, and says which event it was about if that fails. */
  private <T> T call(String name, Call<T> call) {
    String stream = found.get(name);
    try {
      if (stream == null) {
        stream = streams.find(name).getName();
        found.put(name, stream);
      }
      return call.on(stream);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Event '%s': interrupted while waiting for NATS".formatted(name), e);
    } catch (IOException | JetStreamApiException e) {
      found.remove(name);
      throw failed(name, e);
    }
  }

  private static IllegalStateException failed(String name, Throwable cause) {
    return new IllegalStateException(
        "Event '%s': NATS failed: %s".formatted(name, cause.getMessage()), cause);
  }
}
