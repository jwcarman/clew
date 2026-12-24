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

import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.error.TranslatedError;
import org.jwcarman.clew.engine.access.DenialTranslator;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;

/**
 * Turns an {@link AccessDeniedException} thrown during a call, by the method-security proxy around
 * the handler (which checks the call's arguments and result) or by a downstream secured bean, into
 * the JSON-RPC error -32001 {@code Forbidden}, with no data. The exception's message never reaches
 * the client; it is logged at DEBUG by class only. Polls and streams of events do not use it: see
 * {@link DenialTranslator}.
 */
final class AccessDeniedTranslator implements DenialTranslator<AccessDeniedException> {

  private static final Logger LOG = LoggerFactory.getLogger(AccessDeniedTranslator.class);

  private static final ProtocolError FORBIDDEN =
      ProtocolError.of(ErrorCodes.FORBIDDEN, ErrorCodes.FORBIDDEN_MESSAGE);

  @Override
  public Class<AccessDeniedException> exceptionType() {
    return AccessDeniedException.class;
  }

  @Override
  public TranslatedError translate(AccessDeniedException exception) {
    LOG.debug("Call refused: {}", exception.getClass().getName());
    return FORBIDDEN;
  }
}
