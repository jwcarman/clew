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
package org.jwcarman.clew.api.error;

/**
 * What a handler failure turns into for the client: a {@link ToolError} (a tool's error result) or
 * a {@link ProtocolError} (a JSON-RPC error).
 *
 * <p>More outcomes may be added in later versions, so do not switch over this type exhaustively.
 */
public sealed interface TranslatedError permits ToolError, ProtocolError {}
