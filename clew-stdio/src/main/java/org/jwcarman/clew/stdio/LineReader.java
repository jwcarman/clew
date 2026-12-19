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
import java.util.Arrays;

/**
 * Splits a byte stream into lines ended by {@code \n} or {@code \r\n}, holding at most one line's
 * worth of the limit in memory: a longer line is reported as {@link Oversized} and the rest of it
 * is read and thrown away, never buffered whole. A last line with no line ending is still a line.
 * The bytes are returned as they are; the JSON codec decodes them as UTF-8.
 *
 * <p>Not thread-safe: only the transport's reader thread uses it.
 */
final class LineReader {

  /** What {@link #next()} returns. */
  sealed interface Line permits Message, Oversized, End {}

  /**
   * A line within the limit, without its line ending. Equality is by the bytes' content.
   *
   * @param bytes the line's bytes
   */
  record Message(byte[] bytes) implements Line {
    @Override
    public boolean equals(Object other) {
      return other instanceof Message(byte[] otherBytes) && Arrays.equals(bytes, otherBytes);
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
      return "Message" + Arrays.toString(bytes);
    }
  }

  /** A line longer than the limit, which was skipped. */
  record Oversized() implements Line {}

  /** The end of the input. */
  record End() implements Line {}

  private static final int READ_SIZE = 8192;
  private static final int INITIAL_LINE_SIZE = 1024;

  private final InputStream in;
  private final int maxBytes;
  private final byte[] buffer = new byte[READ_SIZE];
  private int position;
  private int limit;
  private boolean ended;
  private byte[] line = new byte[INITIAL_LINE_SIZE];
  private int length;

  /**
   * Creates a reader of {@code in} that accepts lines of up to {@code maxBytes} bytes, not counting
   * the line ending.
   */
  LineReader(InputStream in, int maxBytes) {
    this.in = in;
    this.maxBytes = maxBytes;
  }

  /**
   * Returns the next line, blocking until one is complete or the input ends.
   *
   * @throws IOException if reading fails
   */
  Line next() throws IOException {
    length = 0;
    boolean overflowed = false;
    while (true) {
      if (position == limit && !fill()) {
        return atEnd(overflowed);
      }
      int newline = indexOfNewline();
      int end = newline < 0 ? limit : newline;
      overflowed = overflowed || !append(end - position);
      position = newline < 0 ? limit : newline + 1;
      if (newline >= 0) {
        return finish(overflowed);
      }
    }
  }

  /** The result when the input ends: the unterminated last line, if there is one, else the end. */
  private Line atEnd(boolean overflowed) {
    return overflowed || length > 0 ? finish(overflowed) : new End();
  }

  /** Refills the buffer; returns false at the end of the input. */
  private boolean fill() throws IOException {
    if (ended) {
      return false;
    }
    int read = in.read(buffer);
    if (read < 0) {
      ended = true;
      return false;
    }
    position = 0;
    limit = read;
    return true;
  }

  private int indexOfNewline() {
    for (int i = position; i < limit; i++) {
      if (buffer[i] == '\n') {
        return i;
      }
    }
    return -1;
  }

  /**
   * Appends {@code count} bytes from the buffer to the line, keeping at most one byte past the
   * limit (room for a {@code \r} before the {@code \n}); returns false if the line no longer fits.
   */
  private boolean append(int count) {
    long room = (long) maxBytes + 1 - length;
    if (count > room) {
      return false;
    }
    if (length + count > line.length) {
      long wanted = Math.max((long) line.length * 2, (long) length + count);
      line = Arrays.copyOf(line, (int) Math.min(wanted, (long) maxBytes + 1));
    }
    System.arraycopy(buffer, position, line, length, count);
    length += count;
    return true;
  }

  private Line finish(boolean overflowed) {
    if (overflowed) {
      return new Oversized();
    }
    int size = length > 0 && line[length - 1] == '\r' ? length - 1 : length;
    return size > maxBytes ? new Oversized() : new Message(Arrays.copyOf(line, size));
  }
}
