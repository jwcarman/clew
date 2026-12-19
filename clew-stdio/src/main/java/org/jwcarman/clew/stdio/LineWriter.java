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
package org.jwcarman.clew.stdio;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes whole messages to the protocol stream, one per line. A message is serialized without
 * indentation, so it holds no raw newline (JSON escapes the ones in strings), and then written with
 * its {@code \n} and flushed under one lock, so concurrent requests never interleave.
 *
 * <p>If a write fails, the client has gone: the failure is logged once and every later message is
 * dropped. After {@link #seal()} every message is dropped too.
 */
final class LineWriter {

  private static final Logger LOG = LoggerFactory.getLogger(LineWriter.class);

  private final OutputStream out;
  private final ObjectWriter writer;
  private final Lock lock = new ReentrantLock();
  private boolean open = true;

  /** Creates a writer of {@code out} that serializes with the clew wire mapper. */
  LineWriter(OutputStream out, JsonMapper wire) {
    this.out = out;
    this.writer = wire.writer().without(SerializationFeature.INDENT_OUTPUT);
  }

  /** Writes one message and its line ending, then flushes; drops it once the stream is shut. */
  void write(JsonNode message) {
    byte[] bytes = writer.writeValueAsBytes(message);
    lock.lock();
    try {
      if (!open) {
        LOG.debug("Protocol stream is shut; message dropped");
        return;
      }
      out.write(bytes);
      out.write('\n');
      out.flush();
    } catch (IOException e) {
      open = false;
      LOG.warn(
          "Writing to the protocol stream failed; dropping all further output: {}", e.toString());
    } finally {
      lock.unlock();
    }
  }

  /**
   * Stops all further output. It waits for a write in progress, so no partial line is left behind.
   */
  void seal() {
    lock.lock();
    try {
      open = false;
    } finally {
      lock.unlock();
    }
  }
}
