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
package org.jwcarman.clew.api.app;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jwcarman.clew.api.tool.ClewTool;

/**
 * Links a {@link ClewTool} to an MCP Apps view, an HTML page the client shows with the tool's
 * result. Put it on a tool method, or on the bean's class to link every tool of the bean to one
 * view; a method's own {@code @ClewApp} wins over the class's.
 *
 * <p>The engine writes {@code _meta.ui = {resourceUri, visibility?}} on the tool.
 *
 * <ul>
 *   <li>{@link #value()} is the view's {@code ui://} URI. Empty means {@code ui://<tool name>}, the
 *       shortest path for one view per tool; the tool name must then be a valid view path. On a
 *       class, a value is required.
 *   <li>The path after {@code ui://} uses lowercase letters, digits, {@code .}, {@code _} and
 *       {@code -}, in segments separated by {@code /}; a segment is never {@code .} or {@code ..}.
 *   <li>{@link #visibility()} defaults to both {@link AppVisibility#MODEL} and {@link
 *       AppVisibility#APP}, and is written only when it is not the default. An empty array fails
 *       startup.
 *   <li>A class-level {@code @ClewApp} on a bean with no {@code @ClewTool} method fails startup.
 * </ul>
 *
 * <p>An app-only helper that several views call links to any one of them: the host uses the view
 * only to render that tool's own results, which an app-only helper's never are.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface ClewApp {

  /**
   * The view's {@code ui://} URI; empty, the default, means {@code ui://<tool name>}. Required on a
   * class.
   */
  String value() default "";

  /**
   * Who may call the tool; both the model and the app by default. It must not be empty.
   *
   * <p>The default is not written to the tool's {@code _meta.ui.visibility}.
   */
  AppVisibility[] visibility() default {AppVisibility.MODEL, AppVisibility.APP};
}
