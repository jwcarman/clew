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
package org.jwcarman.clew.engine.internal;

import com.github.victools.jsonschema.generator.MemberScope;
import com.github.victools.jsonschema.module.jakarta.validation.JakartaValidationModule;
import com.github.victools.jsonschema.module.jakarta.validation.JakartaValidationOption;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;

/**
 * The victools Jakarta Validation module, with {@code @Pattern} and {@code @Email(regexp)} anchored
 * as {@link JakartaPatterns} does for a tool parameter, so both keep Jakarta's whole-value meaning.
 * Loaded only when the Jakarta Validation jar is on the class path.
 */
final class AnchoredJakartaModule extends JakartaValidationModule {

  /** The default of {@code @Email(regexp)}: any value, so no pattern. */
  static final String ANY = ".*";

  AnchoredJakartaModule() {
    super(JakartaValidationOption.INCLUDE_PATTERN_EXPRESSIONS);
  }

  @Override
  protected String resolveStringPattern(MemberScope<?, ?> member) {
    if (!member.getType().isInstanceOf(CharSequence.class)) {
      return null;
    }
    String where = member.getDeclaringType().getErasedType().getName() + "." + member.getName();
    Pattern pattern = getAnnotationFromFieldOrGetter(member, Pattern.class, Pattern::groups);
    if (pattern != null) {
      return JakartaPatterns.anchored(pattern.regexp(), pattern.flags(), where);
    }
    Email email = getAnnotationFromFieldOrGetter(member, Email.class, Email::groups);
    if (email != null && !ANY.equals(email.regexp())) {
      return JakartaPatterns.anchored(email.regexp(), email.flags(), where);
    }
    return null;
  }
}
