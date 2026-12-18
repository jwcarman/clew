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
package org.jwcarman.clew.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Describes one argument of a {@link ClewTool} or {@link ClewPrompt} method, or names the variable
 * a {@link ClewResourceTemplate} method parameter binds, or the prompt argument or template
 * variable a {@link ClewCompletion} method parameter receives.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface ClewParam {

  /**
   * The argument name; empty means the Java parameter name, which needs the {@code -parameters}
   * compiler flag.
   */
  String name() default "";

  /** A description of the argument, for the model; empty means none. */
  String description() default "";

  /** Whether the argument must be supplied; parameters of type {@code Optional} never are. */
  boolean required() default true;
}
