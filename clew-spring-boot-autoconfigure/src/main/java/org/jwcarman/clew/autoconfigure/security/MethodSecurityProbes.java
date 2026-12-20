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
package org.jwcarman.clew.autoconfigure.security;

import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.access.prepost.PreFilter;

/**
 * The methods {@link AdvisorCoverage} asks each method-security advisor's pointcut about. Each
 * carries exactly one annotation, and {@link #none()} carries none; the class carries none either,
 * so a pointcut that matches a probe matches it for that annotation alone. They are never called.
 */
final class MethodSecurityProbes {

  /** This class's name, for its native-image hint. */
  static final String NAME = MethodSecurityProbes.class.getName();

  private MethodSecurityProbes() {}

  @PreAuthorize("true")
  void preAuthorize() {
    // A probe: only its annotation is read.
  }

  @PostAuthorize("true")
  void postAuthorize() {
    // A probe: only its annotation is read.
  }

  @PreFilter("true")
  void preFilter() {
    // A probe: only its annotation is read.
  }

  @PostFilter("true")
  void postFilter() {
    // A probe: only its annotation is read.
  }

  @Secured("probe")
  void secured() {
    // A probe: only its annotation is read.
  }

  @RolesAllowed("probe")
  void rolesAllowed() {
    // A probe: only its annotation is read.
  }

  @PermitAll
  void permitAll() {
    // A probe: only its annotation is read.
  }

  @DenyAll
  void denyAll() {
    // A probe: only its annotation is read.
  }

  void none() {
    // A probe that carries nothing: an advisor whose pointcut matches it ignores annotations.
  }
}
