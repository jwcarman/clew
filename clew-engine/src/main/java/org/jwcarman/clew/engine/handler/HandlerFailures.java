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
package org.jwcarman.clew.engine.handler;

import java.util.Objects;
import org.jwcarman.clew.api.ClewElicitationDeclinedException;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.api.TranslatedError;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.internal.Cancellation;
import org.jwcarman.clew.engine.internal.NativeImage;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.methodical.MethodInvocationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.InvalidDefinitionException;

/**
 * Turns a handler's failure into the JSON-RPC error the client receives: the one place a {@link
 * ProtocolError} becomes a wire error, and the failure policy for prompts, resources and
 * completions.
 */
public final class HandlerFailures {

  private static final Logger LOG = LoggerFactory.getLogger(HandlerFailures.class);
  private static final String TOOL_TYPE_HINT =
      " Throw ClewProtocolException to send a protocol error.";

  private final ExceptionTranslators translators;
  private final ObjectMapper wire;
  private final ObjectMapper binding;

  /**
   * Creates the policy over {@code translators}. {@code binding}, the application's mapper, writes
   * the data of a {@link ProtocolError} a handler or translator produced; {@code wire}, clew's own,
   * writes the data of one clew produced itself.
   */
  public HandlerFailures(
      ExceptionTranslators translators, ObjectMapper wire, ObjectMapper binding) {
    this.translators = Objects.requireNonNull(translators, "translators");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.binding = Objects.requireNonNull(binding, "binding");
  }

  /**
   * Returns the JSON-RPC error for {@code error}, a user's: its data is written by the binding
   * mapper. Data that will not serialize is a clew-side failure: it is logged and the client gets
   * only an internal error.
   *
   * @param handlerLabel names the handler in the log, for example {@code tool 'weather'}
   */
  public JsonRpcException fromProtocolError(String handlerLabel, ProtocolError error) {
    return toWire(handlerLabel, error, binding);
  }

  /**
   * Returns the JSON-RPC error for {@code error}, one clew built (such as {@link
   * ProtocolError#resourceNotFound}): its data is clew's, so clew's own mapper writes it and no
   * application Jackson setting can change its shape.
   *
   * @param handlerLabel names the handler or method in the log, for example {@code resources/read}
   */
  public JsonRpcException fromClewProtocolError(String handlerLabel, ProtocolError error) {
    return toWire(handlerLabel, error, wire);
  }

  private static JsonRpcException toWire(
      String handlerLabel, ProtocolError error, ObjectMapper mapper) {
    JsonNode data;
    try {
      data = error.data() == null ? null : mapper.valueToTree(error.data());
    } catch (RuntimeException e) {
      // In a native image, data Jackson cannot describe is a type named only in a handler's body.
      RuntimeException logged =
          NativeImage.inImage() && e instanceof InvalidDefinitionException
              ? NativeImage.missingBinding(error.data().getClass(), e)
              : e;
      LOG.warn(
          "The data of protocol error {} from {} could not be serialized; the client was told only"
              + " \"{}\"",
          error.code(),
          LogSafe.clientString(handlerLabel),
          ErrorCodes.INTERNAL_ERROR_MESSAGE,
          logged);
      return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
    return new JsonRpcException.ProtocolError(error.code(), error.message(), data);
  }

  /**
   * Returns the JSON-RPC error for an exception a prompt, resource or completion handler threw.
   *
   * <p>A cancellation or a {@link JsonRpcException} is rethrown as it is; a bad argument is invalid
   * params naming it; an {@link Error} cause of clew's invoker wrapper is rethrown; a translator's
   * {@link ProtocolError} or a {@link ClewProtocolException} is sent; a {@link
   * ClewElicitationDeclinedException} (the user declined or cancelled, not a server fault) is an
   * internal error logged at DEBUG; anything else, a tool's {@link ToolError} or {@link
   * ClewToolException} included, is logged at WARN and the client gets only an internal error.
   *
   * @param handlerLabel names the handler in the log, for example {@code prompt 'greeting'}
   */
  public JsonRpcException toProtocolFailure(String handlerLabel, RuntimeException thrown) {
    if (Cancellation.isCancellation(thrown) || thrown instanceof JsonRpcException) {
      throw thrown;
    }
    if (thrown instanceof ArgumentException argument) {
      return invalidParams(handlerLabel, argument);
    }
    // Only clew's own invoker wrapper is unwrapped: a checked exception from the handler body
    // arrives as a MethodInvocationException whose cause is the original.
    Throwable cause = thrown;
    if (thrown instanceof MethodInvocationException && thrown.getCause() != null) {
      cause = thrown.getCause();
    }
    if (cause instanceof Error error) {
      throw error;
    }
    String label = LogSafe.clientString(handlerLabel);
    TranslatedError translated;
    try {
      translated = translators.translate(cause).orElse(null);
    } catch (RuntimeException translatorFailure) {
      return translatorFailed(label, cause, translatorFailure);
    }
    if (translated instanceof ProtocolError error) {
      return fromProtocolError(label, error);
    }
    // Outside a tool a decline has no spec error, so it is an internal error; it is the user's
    // choice, not a server fault, so it is not warned about. A translator's ToolError changes
    // neither.
    if (cause instanceof ClewElicitationDeclinedException declined) {
      LOG.debug(
          "{} stopped because the user {} the elicitation; the client was told only \"{}\"",
          label,
          declined.isCancelled() ? "cancelled" : "declined",
          ErrorCodes.INTERNAL_ERROR_MESSAGE);
      return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
    // A matching translator wins over the exception's own error, as in the tool path: one that
    // returns a ToolError for a ClewProtocolException subclass leads to the internal error below.
    if (translated == null && cause instanceof ClewProtocolException protocol) {
      LOG.debug("{} failed with a protocol error for the client", label, protocol);
      return fromProtocolError(label, protocol.protocolError());
    }
    boolean toolType = translated instanceof ToolError || cause instanceof ClewToolException;
    LOG.warn(
        "{} failed with {}; the client was told only \"{}\".{}",
        label,
        cause.getClass().getName(),
        ErrorCodes.INTERNAL_ERROR_MESSAGE,
        toolType ? TOOL_TYPE_HINT : "",
        cause);
    return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
  }

  private static JsonRpcException invalidParams(String handlerLabel, ArgumentException argument) {
    // The cause's message would quote the client's value, so only its class is logged.
    if (LOG.isDebugEnabled()) {
      LOG.debug(
          "{}: argument '{}' could not be bound ({}); the client was told \"{}\"",
          LogSafe.clientString(handlerLabel),
          argument.parameterName(),
          argument.getCause() == null ? "missing" : argument.getCause().getClass().getName(),
          argument.getMessage());
    }
    return new JsonRpcException.InvalidParams(argument.getMessage());
  }

  /**
   * Returns the JSON-RPC error for a prompt or completion handler that returned {@code null}, which
   * is a handler failure: it is logged at WARN and the client gets only an internal error.
   *
   * @param handlerLabel names the handler in the log, for example {@code prompt 'greeting'}
   */
  public JsonRpcException nullResult(String handlerLabel) {
    return badResult(handlerLabel, "returned null");
  }

  /**
   * Returns the JSON-RPC error for a handler whose result is its own fault (it returned null, or a
   * list holding null): it is logged at WARN and the client gets only an internal error.
   *
   * @param handlerLabel names the handler in the log, for example {@code prompt 'greeting'}
   * @param problem what the handler did, such as {@code "returned null"}
   */
  public JsonRpcException badResult(String handlerLabel, String problem) {
    if (LOG.isWarnEnabled()) {
      LOG.warn(
          "{} {}; the client was told only \"{}\". Return a value, or throw"
              + " ClewProtocolException to send a protocol error.",
          LogSafe.clientString(handlerLabel),
          problem,
          ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
    return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
  }

  private static JsonRpcException translatorFailed(
      String label, Throwable cause, RuntimeException translatorFailure) {
    boolean returnedNull = ExceptionTranslators.returnedNull(translatorFailure);
    LOG.warn(
        "{} failed with {}; its translator {}; the client was told only \"{}\"",
        label,
        cause.getClass().getName(),
        returnedNull ? "returned null" : "threw " + translatorFailure.getClass().getName(),
        ErrorCodes.INTERNAL_ERROR_MESSAGE,
        cause);
    if (!returnedNull && translatorFailure != cause) {
      LOG.warn(
          "The translator for {} used by {} threw",
          cause.getClass().getName(),
          label,
          translatorFailure);
    }
    return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
  }
}
