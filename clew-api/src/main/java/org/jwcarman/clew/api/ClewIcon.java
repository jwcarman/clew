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
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTool;

/**
 * An icon a client may show for a tool, prompt, resource or resource template. Repeat it for
 * several icons, for example a light and a dark one. Put it on the same method as the handler
 * annotation ({@link ClewTool}, {@link ClewPrompt}, {@link ClewResource} or {@link
 * ClewResourceTemplate}); on any other method it is ignored.
 *
 * <p>The {@link #src()} must be an {@code https:} URI with a host, no user information and a port,
 * if any, from 1 to 65535, or a {@code data:} URI of an image ({@code
 * data:image/<type>[;parameters], <data>}, the data not empty) of at most 64 KiB in UTF-8, because
 * it rides on every list result; anything else, including a plain {@code http:} one, fails startup
 * naming the handler and the reason. A handler may have at most 8 icons, or startup fails. The
 * server's own icons are set with {@code clew.server.icons}.
 *
 * <p>An SVG icon ({@code image/svg+xml}) can carry script. Clients render it, and clew does not
 * sanitise it: embed only images you trust.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Repeatable(ClewIcons.class)
public @interface ClewIcon {

  /**
   * The icon's location: an {@code https:} URI with a host, or a {@code data:image/...} URI that
   * embeds the image, at most 64 KiB in UTF-8.
   */
  String src();

  /** The icon's MIME type, such as {@code image/png}; empty means not stated. */
  String mimeType() default "";

  /**
   * The sizes the icon is available in, each {@code <width>x<height>} in positive whole numbers
   * (such as {@code 48x48}) or {@code any}; empty means none.
   */
  String[] sizes() default {};

  /** The theme the icon is meant for; {@link Theme#DEFAULT} means not stated. */
  Theme theme() default Theme.DEFAULT;
}
