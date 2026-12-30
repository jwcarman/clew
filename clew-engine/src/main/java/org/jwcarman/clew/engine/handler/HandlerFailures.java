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
import java.util.Optional;
import java.util.function.Supplier;
import org.jwcarman.clew.api.elicit.ClewElicitationDeclinedException;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.error.TranslatedError;
import org.jwcarman.clew.engine.access.DenialTranslator;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.clew.engine.internal.Cancellation;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.methodical.MethodInvocationException;
import org.jwcarman.methodical.ParameterResolutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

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
  private final Warnings warnings;

  /** Whether access denials get the Events extension's own error. */
  private final boolean events;

  /** How a warning about an exception is logged. */
  private enum Warnings {
    /** With the exception. */
    WHOLE {
      @Override
      void log(Throwable thrown, String message, Object... arguments) {
        LOG.atWarn().setCause(thrown).log(message, arguments);
      }
    },

    /** Without the exception, which is logged at DEBUG. */
    WITHOUT_MESSAGES {
      @Override
      void log(Throwable thrown, String message, Object... arguments) {
        LOG.atWarn().log(message, arguments);
        LOG.atDebug().setCause(thrown).log(message, arguments);
      }
    };

    /** Logs {@code message}, which must not quote {@code thrown}'s own. */
    abstract void log(Throwable thrown, String message, Object... arguments);
  }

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
    this.warnings = Warnings.WHOLE;
    this.events = false;
  }

  private HandlerFailures(HandlerFailures policy, Warnings warnings, boolean events) {
    this.translators = policy.translators;
    this.wire = policy.wire;
    this.binding = policy.binding;
    this.warnings = warnings;
    this.events = events;
  }

  /**
   * Returns this policy for code that handles values the log must not show, such as an event's
   * payload: the message of an exception it throws may quote one. Clients get the same answers. A
   * warning names an exception by its class only, and the exception itself is logged at DEBUG.
   */
  public HandlerFailures withoutExceptionMessages() {
    return new HandlerFailures(this, Warnings.WITHOUT_MESSAGES, events);
  }

  /**
   * Returns this policy for an event's beans, whose access denials have an error of their own:
   * -32024 {@code Forbidden}, with no data. A denial is a failure that an integration's {@link
   * DenialTranslator} would translate, so a translator the application registered for it still
   * wins.
   */
  public HandlerFailures forEvents() {
    return new HandlerFailures(this, warnings, true);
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
   * Returns the JSON-RPC error for {@code error}, one clew built (such as the "Resource not found"
   * of {@code resources/read}): its data is clew's, so clew's own mapper writes it and no
   * application Jackson setting can change its shape.
   *
   * @param handlerLabel names the handler or method in the log, for example {@code resources/read}
   */
  public JsonRpcException fromClewProtocolError(String handlerLabel, ProtocolError error) {
    return toWire(handlerLabel, error, wire);
  }

  private JsonRpcException toWire(String handlerLabel, ProtocolError error, ObjectMapper mapper) {
    JsonNode data;
    try {
      data = error.data() == null ? null : mapper.valueToTree(error.data());
    } catch (JacksonException e) {
      warnings.log(
          e,
          "The data of protocol error {} from {} could not be serialized; the client was told only"
              + " \"{}\"",
          error.code(),
          handlerLabel,
          ErrorCodes.INTERNAL_ERROR_MESSAGE);
      return internalError();
    }
    return new JsonRpcException.ProtocolError(error.code(), error.message(), data);
  }

  /**
   * Returns the JSON-RPC error for an exception a prompt, resource or completion handler threw.
   *
   * <p>A cancellation or a {@link JsonRpcException} is rethrown as it is; a bad argument is invalid
   * params naming it; an access denial during an event poll is as {@link #forEvents} says; an
   * {@link Error} cause of clew's invoker wrapper is rethrown, and ends the request's thread; a
   * translator's {@link ProtocolError} or a {@link ClewProtocolException} is sent; a {@link
   * ClewElicitationDeclinedException} (the user declined or cancelled, not a server fault) is an
   * internal error logged at DEBUG; anything else, a tool's {@link ToolError} or {@link
   * ClewToolException} included, is logged at WARN and the client gets only an internal error.
   *
   * @param handlerLabel names the handler in the log, for example {@code prompt 'greeting'}
   */
  public JsonRpcException toProtocolFailure(String handlerLabel, RuntimeException thrown) {
    return toProtocolFailure(handlerLabel, null, thrown);
  }

  /**
   * As {@link #toProtocolFailure(String, RuntimeException)}, for an exception {@code handler}
   * threw: an argument that breaks a Jakarta Validation constraint, when Spring validates the bean
   * and no translator matches, is invalid params naming it too.
   */
  public JsonRpcException toProtocolFailure(
      String handlerLabel, HandlerMethod handler, RuntimeException thrown) {
    Throwable cause = unwrap(thrown);
    if (thrown instanceof ParameterResolutionException argument) {
      return invalidParams(handlerLabel, argument.getMessage(), bindingProblem(argument));
    }
    if (events && isDenial(cause)) {
      LOG.debug("{} refused the caller: {}", handlerLabel, cause.getClass().getName());
      return new JsonRpcException.ProtocolError(
          ErrorCodes.EVENT_FORBIDDEN, ErrorCodes.EVENT_FORBIDDEN_MESSAGE);
    }
    Translation translation = translate(translators, handlerLabel, cause, warnings);
    if (translation instanceof Translation.TranslatorFailed) {
      return internalError();
    }
    TranslatedError translated =
        translation instanceof Translation.Translated(TranslatedError found) ? found : null;
    if (translated instanceof ProtocolError error) {
      return fromProtocolError(handlerLabel, error);
    }
    // Outside a tool a decline has no spec error, so it is an internal error; it is the user's
    // choice, not a server fault, so it is not warned about. A translator's ToolError changes
    // neither.
    if (cause instanceof ClewElicitationDeclinedException declined) {
      LOG.debug(
          "{} stopped because the user {} the elicitation; the client was told only \"{}\"",
          handlerLabel,
          declined.isCancelled() ? "cancelled" : "declined",
          ErrorCodes.INTERNAL_ERROR_MESSAGE);
      return internalError();
    }
    // A matching translator wins over the exception's own error, as in the tool path: one that
    // returns a ToolError for a ClewProtocolException subclass leads to the internal error below.
    if (translated == null && cause instanceof ClewProtocolException protocol) {
      LOG.debug("{} failed with a protocol error for the client", handlerLabel, protocol);
      return fromProtocolError(handlerLabel, protocol.protocolError());
    }
    Optional<String> refused =
        translated == null ? refusedArgument(handler, cause) : Optional.empty();
    if (refused.isPresent()) {
      return invalidParams(handlerLabel, refused.get(), cause.getClass().getName());
    }
    boolean toolType = translated instanceof ToolError || cause instanceof ClewToolException;
    warnings.log(
        cause,
        "{} failed with {}; the client was told only \"{}\".{}",
        handlerLabel,
        cause.getClass().getName(),
        ErrorCodes.INTERNAL_ERROR_MESSAGE,
        toolType ? TOOL_TYPE_HINT : "");
    return internalError();
  }

  /** The argument Spring's validation refused; empty without a handler or Jakarta Validation. */
  private static Optional<String> refusedArgument(HandlerMethod handler, Throwable cause) {
    return handler != null && AnnotationModules.hasJakarta()
        ? ArgumentConstraints.refusal(handler, cause)
        : Optional.empty();
  }

  /** Whether the translator that matches {@code cause} is an integration's for access denials. */
  private boolean isDenial(Throwable cause) {
    return translators
        .find(cause.getClass())
        .filter(DenialTranslator.class::isInstance)
        .isPresent();
  }

  /**
   * Returns the failure a handler's exception stands for once clew's own invoker wrapper is
   * removed: a checked exception from the handler body arrives as a {@link
   * MethodInvocationException} whose cause is the original. No general cause-chain search is made.
   *
   * <p>A cancellation or a {@link JsonRpcException} is rethrown as it is, and so is an {@link
   * Error} (an assertion, {@code OutOfMemoryError}, a linkage failure): none is a handler failure
   * to translate or downgrade. Nothing catches an {@code Error}: it ends the request's thread.
   *
   * @throws RuntimeException {@code thrown} itself, if it is a cancellation or a JSON-RPC error
   * @throws Error {@code thrown} or its cause, if it is one
   */
  public static Throwable unwrap(Throwable thrown) {
    if (thrown instanceof RuntimeException runtime
        && (Cancellation.isCancellation(runtime) || runtime instanceof JsonRpcException)) {
      throw runtime;
    }
    Throwable cause = thrown;
    if (thrown instanceof MethodInvocationException && thrown.getCause() != null) {
      cause = thrown.getCause();
    }
    if (cause instanceof Error error) {
      throw error;
    }
    return cause;
  }

  /** What the registered translators make of a handler's failure. */
  public sealed interface Translation {

    /**
     * A translator matched and returned this error.
     *
     * @param error the translator's error, a {@link ProtocolError} or a {@link ToolError}
     */
    record Translated(TranslatedError error) implements Translation {}

    /** No translator matches the failure. */
    record None() implements Translation {}

    /**
     * The translator that matches threw or returned null. It is already logged, once, and the
     * client gets only a generic failure.
     */
    record TranslatorFailed() implements Translation {}
  }

  /**
   * Translates {@code cause} with the translator that matches its class. A translator that throws
   * or returns null is a clew-side failure: it is logged at WARN here, once for the failure it was
   * given and once for its own, and the result is {@link Translation.TranslatorFailed}.
   *
   * @param translators the registered translators
   * @param label names the handler in the log, for example {@code tool 'weather'}
   * @param cause the failure, as {@link #unwrap} returns it
   */
  public static Translation translate(
      ExceptionTranslators translators, String label, Throwable cause) {
    return translate(translators, label, cause, Warnings.WHOLE);
  }

  private static Translation translate(
      ExceptionTranslators translators, String label, Throwable cause, Warnings warnings) {
    try {
      return translators
          .translate(cause)
          .<Translation>map(Translation.Translated::new)
          .orElseGet(Translation.None::new);
    } catch (RuntimeException translatorFailure) {
      boolean returnedNull = ExceptionTranslators.returnedNull(translatorFailure);
      // Log both failures as they are; neither is changed (the handler's may be a shared instance).
      warnings.log(
          cause,
          "{} failed with {}; its translator {}; the client was told only a generic failure",
          label,
          cause.getClass().getName(),
          returnedNull ? "returned null" : "threw " + translatorFailure.getClass().getName());
      if (!returnedNull && translatorFailure != cause) {
        warnings.log(
            translatorFailure,
            "The translator for {} used by {} threw",
            cause.getClass().getName(),
            label);
      }
      return new Translation.TranslatorFailed();
    }
  }

  /**
   * Runs {@code render}, which builds and serializes a handler's result. A value the application
   * mapper cannot write (such as a {@code _meta} value) is not a protocol error the handler chose,
   * so it is an internal error and its text never reaches the client. Any other failure is a clew
   * bug and leaves for the transport, which answers it the same way.
   *
   * @param label names the handler in the log, for example {@code prompt 'greeting'}
   * @throws JsonRpcException.InternalError if {@code render} cannot write a value
   */
  public static JsonNode write(String label, Supplier<JsonNode> render) {
    try {
      return render.get();
    } catch (JacksonException e) {
      LOG.warn(
          "The result of {} could not be written; the client was told only \"{}\"",
          label,
          ErrorCodes.INTERNAL_ERROR_MESSAGE,
          e);
      throw internalError();
    }
  }

  /** Returns {@code label} with its first letter capitalised, to start a sentence. */
  public static String capitalised(String label) {
    return Character.toUpperCase(label.charAt(0)) + label.substring(1);
  }

  private static JsonRpcException.InternalError internalError() {
    return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
  }

  /** {@code problem} is for the log alone: it must not quote the client's value. */
  private static JsonRpcException invalidParams(
      String handlerLabel, String message, String problem) {
    LOG.debug("{}: the client was told \"{}\" ({})", handlerLabel, message, problem);
    return new JsonRpcException.InvalidParams(message);
  }

  /**
   * Why an argument could not be bound, for the log: the class of the cause, whose message would
   * quote the client's value, or the reason when there is none.
   */
  public static String bindingProblem(ParameterResolutionException argument) {
    Throwable cause = argument.getCause();
    return cause == null ? argument.reason().name() : cause.getClass().getName();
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
          handlerLabel,
          problem,
          ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
    return internalError();
  }
}
