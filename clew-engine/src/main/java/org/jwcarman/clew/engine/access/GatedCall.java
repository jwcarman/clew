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
package org.jwcarman.clew.engine.access;

import java.lang.reflect.Method;
import org.jwcarman.clew.api.ClewIdentity;

/**
 * One bound call as a {@link HandlerGate} sees it.
 *
 * @param method the handler method
 * @param bean the bean it is called on
 * @param arguments the converted values the method receives, in parameter order, including any
 *     {@code ClewContext}; not copied, so a gate must not modify it
 * @param caller who is calling
 * @param taskRun true if this call is a step of a task (the first run, a resume or a takeover)
 *     rather than a live request
 */
public record GatedCall(
    Method method, Object bean, Object[] arguments, ClewIdentity caller, boolean taskRun) {}
