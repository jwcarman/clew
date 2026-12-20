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
 * MCP's Streamable HTTP transport on Spring MVC.
 *
 * <p><strong>Internal.</strong> This package is not part of clew's API: it may change in any minor
 * version, without notice. Write against {@code clew-api} and {@code clew-model} instead. One type
 * is a supported exception, which an application may implement and supply as a bean: {@link
 * ClewIdentityResolver}. The transport's settings come from the {@code clew.http.*} properties
 * only.
 */
package org.jwcarman.clew.http;
