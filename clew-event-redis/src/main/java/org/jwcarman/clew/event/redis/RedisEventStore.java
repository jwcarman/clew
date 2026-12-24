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
package org.jwcarman.clew.event.redis;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jwcarman.clew.api.ClewBeta;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.task.VirtualThreadTaskExecutor;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * An {@link EventStore} in Redis 7.0 or later, standalone, replicated or clustered. The events of
 * one name are one stream, at {@code <prefix><name>}, and nothing is kept beside it: the stream
 * itself remembers its newest entry and the newest one deleted, also when it is empty. Each
 * operation on a name is one Lua script over its one key, so a read sees the events, the head and
 * what was dropped as they are at one moment.
 *
 * <p>A position is {@code redis:} and a stream entry's ID, {@code <milliseconds>-<sequence>}, and
 * the milliseconds are the append time. Redis assigns both, by the clock of the server, and never
 * lets them decrease, even if that clock goes back.
 *
 * <p>An append publishes one empty message on the channel that has the name of the stream's key,
 * and a store with a {@linkplain #subscribe subscription} listens there, on one connection for all
 * of them. That needs the right to use the channels {@code <prefix>*}, which Redis gives no user
 * but the default one by itself. Without it events are stored and read as ever, and nobody is told.
 * The store must be {@linkplain #destroy destroyed} to end that connection; Spring does so for a
 * bean.
 *
 * <p>An event is stored at once and never joins the caller's transaction. clew's bridge appends
 * after the transaction has committed, so an event is lost, and logged, if Redis fails just then.
 * The publisher waits for that and keeps its database connection meanwhile, for as long as the
 * client's command timeout: 60 seconds by default, unless {@code spring.data.redis.timeout} is set.
 *
 * <p><strong>Redis can lose events.</strong>
 *
 * <ul>
 *   <li>A failover to a replica that lags loses the newest events, some of which clients may have
 *       read.
 *   <li>An eviction policy that may evict keys without an expiry ({@code allkeys-*}) can drop a
 *       whole stream. Use {@code noeviction} or a {@code volatile-*} policy: the streams never
 *       expire.
 *   <li>Only clew may trim the streams. Redis does not record what {@code XTRIM}, or {@code XADD}
 *       with {@code MAXLEN}, drops, so no client is told of it.
 * </ul>
 *
 * <p>A client is told that it missed events only if its position is then past the head, and it goes
 * on from the head. Any other client is not told, and neither is that one once a later event has
 * been appended, because the head is then past its position again.
 */
@ClewBeta
public final class RedisEventStore implements EventStore, SmartLifecycle, DisposableBean {

  /** What a position starts with, so that no other store's is taken for one of this store's. */
  private static final String PREFIX = "redis:";

  /** Below the web server, which stops at {@code DEFAULT_PHASE - 2048}. */
  private static final int PHASE = DEFAULT_PHASE - 4096;

  /**
   * Takes the stream, then the ID, time and payload of each event. The events are stored once the
   * script gets to {@code PUBLISH}, so {@code pcall} ignores its failure, as for a user without the
   * right to.
   */
  private static final RedisScript<Void> APPEND =
      RedisScript.of(
          """
          for i = 1, #ARGV, 3 do
            redis.call('XADD', KEYS[1], '*',
              'id', ARGV[i], 'occurredAt', ARGV[i + 1], 'data', ARGV[i + 2])
          end
          redis.pcall('PUBLISH', KEYS[1], '')
          """);

  /**
   * Takes the stream, the range start just after the reader's position, the start to read from, and
   * the limit. Returns a flat list: the last ID given, the highest ID deleted, the ID of the first
   * entry after the position, or an empty string, and then four values for each entry read.
   */
  private static final RedisScript<?> READ =
      RedisScript.of(
          """
          if redis.call('EXISTS', KEYS[1]) == 0 then return {'0-0', '0-0', ''} end
          local reply = redis.call('XINFO', 'STREAM', KEYS[1])
          local info = {}
          for i = 1, #reply, 2 do info[reply[i]] = reply[i + 1] end
          local dropped = info['max-deleted-entry-id']
          if not dropped then
            return redis.error_reply('ERR clew-event-redis needs Redis 7.0 or later')
          end
          local first = redis.call('XRANGE', KEYS[1], ARGV[1], '+', 'COUNT', 1)[1]
          local page = {info['last-generated-id'], dropped, first and first[1] or ''}
          for _, entry in ipairs(redis.call('XRANGE', KEYS[1], ARGV[2], '+', 'COUNT', ARGV[3])) do
            local fields = entry[2]
            page[#page + 1] = entry[1]
            page[#page + 1] = fields[2]
            page[#page + 1] = fields[4]
            page[#page + 1] = fields[6]
          end
          return page
          """,
          List.class);

  /**
   * Takes the stream and the last millisecond to drop. Redis records the highest ID that XDEL
   * deletes, but not what XTRIM does, so the newest entry to drop goes by XDEL.
   */
  private static final RedisScript<Void> TRIM =
      RedisScript.of(
          """
          local newest = redis.call('XREVRANGE', KEYS[1], ARGV[1], '-', 'COUNT', 1)[1]
          if newest then
            redis.call('XDEL', KEYS[1], newest[1])
            redis.call('XTRIM', KEYS[1], 'MINID', newest[1])
          end
          """);

  private final StringRedisTemplate redis;
  private final String keyPrefix;

  /** Holds the connection for all subscriptions, from the first to the last. */
  private final RedisMessageListenerContainer channels;

  /**
   * Held while a subscription is added or removed. The container does not allow for both at once: a
   * listener that is added while the last one goes may wait for ever.
   */
  private final ReentrantLock changing = new ReentrantLock();

  /** An entry's ID, which Redis orders by its two numbers. */
  private record EntryId(long millis, long sequence) implements Comparable<EntryId> {

    /** Past every log's head: what a position that this store did not make is read as. */
    static final EntryId LOST = new EntryId(Long.MAX_VALUE, Long.MAX_VALUE);

    static EntryId parse(String position) {
      int dash = position.indexOf('-');
      if (dash < 0 || !position.startsWith(PREFIX)) {
        return LOST;
      }
      try {
        long millis = Long.parseLong(position.substring(PREFIX.length(), dash));
        long sequence = Long.parseLong(position.substring(dash + 1));
        return millis < 0 || sequence < 0 ? LOST : new EntryId(millis, sequence);
      } catch (NumberFormatException _) {
        return LOST;
      }
    }

    @Override
    public int compareTo(EntryId other) {
      int byTime = Long.compare(millis, other.millis);
      return byTime == 0 ? Long.compare(sequence, other.sequence) : byTime;
    }

    @Override
    public String toString() {
      return millis + "-" + sequence;
    }
  }

  /**
   * What {@link #READ} found, as positions; {@code first} is the prefix alone if no entry is after
   * the position.
   */
  private record Page(String head, String dropped, String first, List<StoredEvent> events) {}

  /**
   * Creates a store over the given template.
   *
   * @param redis the template whose connection holds the events, without transaction support
   * @param keyPrefix what the key of every stream starts with; not blank
   * @throws IllegalArgumentException if {@code keyPrefix} is blank
   */
  public RedisEventStore(StringRedisTemplate redis, String keyPrefix) {
    this.redis = Objects.requireNonNull(redis, "redis");
    if (keyPrefix.isBlank()) {
      throw new IllegalArgumentException("The key prefix must not be blank");
    }
    this.keyPrefix = keyPrefix;
    this.channels = new RedisMessageListenerContainer();
    channels.setConnectionFactory(redis.getRequiredConnectionFactory());
    // What a subscription runs returns at once, so the client's own thread may run it.
    channels.setTaskExecutor(Runnable::run);
    // Jedis has a thread wait for messages; Lettuce does not use this.
    channels.setSubscriptionExecutor(new VirtualThreadTaskExecutor("clew-event-redis-"));
    channels.afterPropertiesSet();
    // Without a listener this opens no connection.
    channels.start();
  }

  /**
   * {@inheritDoc}
   *
   * <p>The events of one name are stored together or not at all. Each name takes a call of its own,
   * because a Redis Cluster may keep their streams on different nodes.
   */
  @Override
  public void append(List<NewEvent> events) {
    events.stream()
        .collect(Collectors.groupingBy(NewEvent::name, LinkedHashMap::new, Collectors.toList()))
        .forEach(this::append);
  }

  private void append(String name, List<NewEvent> events) {
    Object[] values =
        events.stream()
            .flatMap(event ->
                Stream.of(
                    event.eventId(),
                    Long.toString(event.occurredAt().toEpochMilli()),
                    event.json()))
            .toArray();
    redis.execute(APPEND, keys(name), values);
  }

  /**
   * {@inheritDoc}
   *
   * <p>After the connection was lost, the Redis client subscribes again by itself.
   */
  @Override
  public EventSubscription subscribe(String name, Runnable onAppend) {
    MessageListener listener = (_, _) -> onAppend.run();
    changing.lock();
    try {
      channels.addMessageListener(listener, ChannelTopic.of(keyPrefix + name));
    } catch (RuntimeException e) {
      // The container keeps a listener that it could not subscribe.
      removeAfter(e, listener);
      throw e;
    } finally {
      changing.unlock();
    }
    return () -> remove(listener);
  }

  private void removeAfter(RuntimeException failure, MessageListener listener) {
    try {
      channels.removeMessageListener(listener);
    } catch (RuntimeException e) {
      failure.addSuppressed(e);
    }
  }

  private void remove(MessageListener listener) {
    changing.lock();
    try {
      channels.removeMessageListener(listener);
    } finally {
      changing.unlock();
    }
  }

  /** Lets the store tell of events; needed only after a {@link #stop}. */
  @Override
  public void start() {
    channels.start();
  }

  /**
   * Ends the connection that tells of events; until the next {@link #start} nobody is told. The
   * store can still append and read.
   */
  @Override
  public void stop() {
    channels.stop();
  }

  @Override
  public boolean isRunning() {
    return channels.isRunning();
  }

  /**
   * {@inheritDoc}
   *
   * <p>After the web server has stopped, and before the Redis client does, whose phase is 0. A
   * connection that is being made when its client stops may never come about or fail, and to stop
   * would then wait for it for ever.
   */
  @Override
  public int getPhase() {
    return PHASE;
  }

  /** Does what {@link #stop} does. */
  @Override
  public void destroy() {
    stop();
  }

  @Override
  public String head(String name) {
    return page(name, EntryId.LOST, 0, 1).head();
  }

  @Override
  public EventRead read(String name, String after, Instant notBefore, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be at least 1, not " + limit);
    }
    EntryId from = EntryId.parse(after);
    Page page = page(name, from, notBefore == null ? 0 : notBefore.toEpochMilli(), limit);
    List<StoredEvent> events = page.events();
    boolean lost = from.compareTo(EntryId.parse(page.head())) > 0;
    boolean dropped = EntryId.parse(page.dropped()).compareTo(from) > 0;
    boolean skipped =
        !page.first().equals(events.isEmpty() ? PREFIX : events.getFirst().position());
    // Without an event, the reader is at the head or has missed everything up to it.
    String next = events.isEmpty() ? page.head() : events.getLast().position();
    return new EventRead(events, next, lost || dropped || skipped, next.equals(page.head()));
  }

  /** Reads after {@code from}, but nothing appended before {@code earliest}. */
  private Page page(String name, EntryId from, long earliest, int limit) {
    String after = "(" + from;
    String start = earliest > from.millis() ? earliest + "-0" : after;
    // Only parsed positions get here, so none can be more than an ID to Redis.
    List<?> reply =
        (List<?>) redis.execute(READ, keys(name), after, start, Integer.toString(limit));
    if (reply == null) {
      throw new IllegalStateException(
          "Redis has only queued the read: do not read events in a transaction that uses a Redis"
              + " template with transaction support");
    }
    List<String> values = reply.stream().map(String.class::cast).toList();
    List<StoredEvent> events = new ArrayList<>();
    for (int i = 3; i < values.size(); i += 4) {
      String position = PREFIX + values.get(i);
      events.add(
          new StoredEvent(
              position,
              values.get(i + 1),
              Instant.ofEpochMilli(Long.parseLong(values.get(i + 2))),
              Instant.ofEpochMilli(EntryId.parse(position).millis()),
              values.get(i + 3)));
    }
    return new Page(PREFIX + values.get(0), PREFIX + values.get(1), PREFIX + values.get(2), events);
  }

  /**
   * {@inheritDoc}
   *
   * <p>One script drops them all, and Redis serves nothing else meanwhile.
   */
  @Override
  public void trim(String name, Instant appendedBefore) {
    long before = appendedBefore.toEpochMilli();
    if (before > 0) {
      redis.execute(TRIM, keys(name), Long.toString(before - 1));
    }
  }

  private List<String> keys(String name) {
    return List.of(keyPrefix + name);
  }
}
