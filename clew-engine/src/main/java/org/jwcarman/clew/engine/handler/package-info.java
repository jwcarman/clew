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
/**
 * The handler model every primitive shares: one parameter and result model per method, derived once
 * at startup, with argument binding and invocation built on it, and the failure policy and
 * exception translators every handler type uses.
 *
 * <p><strong>Internal.</strong> This package is not part of clew's API: it may change in any minor
 * version, without notice. Write against {@code clew-api} and {@code clew-model} instead. The
 * exceptions are {@link ExceptionTranslators} and {@link StringConverter}, supported override
 * points whose class Javadoc says what users may rely on.
 */
package org.jwcarman.clew.engine.handler;
