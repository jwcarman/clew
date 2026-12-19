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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * A standard input the test writes to: each {@link #send} queues bytes and {@link #end()} the end
 * of the input. {@link #ended} opens once the reader has seen the end.
 */
final class ScriptedInput extends InputStream {

  private static final byte[] END = new byte[0];

  final CountDownLatch ended = new CountDownLatch(1);

  private final BlockingQueue<byte[]> chunks = new LinkedBlockingQueue<>();
  private byte[] current = new byte[0];
  private int position;
  private boolean atEnd;

  /** Queues {@code line} and a {@code \n}. */
  ScriptedInput line(String line) {
    return send(line + "\n");
  }

  /** Queues raw text. */
  ScriptedInput send(String text) {
    return send(text.getBytes(StandardCharsets.UTF_8));
  }

  /** Queues raw bytes. */
  ScriptedInput send(byte[] bytes) {
    chunks.add(bytes);
    return this;
  }

  /** Ends the input once everything queued has been read. */
  ScriptedInput end() {
    chunks.add(END);
    return this;
  }

  @Override
  public int read() throws IOException {
    byte[] one = new byte[1];
    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
  }

  @Override
  public int read(byte[] buffer, int offset, int length) throws IOException {
    if (atEnd) {
      return -1;
    }
    while (position == current.length) {
      try {
        current = chunks.take();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException(e);
      }
      position = 0;
      if (current == END) {
        atEnd = true;
        ended.countDown();
        return -1;
      }
    }
    int count = Math.min(length, current.length - position);
    System.arraycopy(current, position, buffer, offset, count);
    position += count;
    return count;
  }

  @Override
  public void close() {
    end();
  }
}
