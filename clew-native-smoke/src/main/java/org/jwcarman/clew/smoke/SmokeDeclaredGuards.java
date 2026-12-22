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
package org.jwcarman.clew.smoke;

import jakarta.annotation.security.RolesAllowed;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jwcarman.clew.api.tool.ClewTool;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;

/**
 * Tools whose method-security annotation is not on the handler method itself: on an interface
 * method it implements (directly or through another interface), on a superclass method it
 * overrides, on its class, or on an annotation of its own. Each refuses a read-only token. In a
 * native image clew finds each annotation only if its build-time hints let it read the type that
 * declares it; a missing hint lets every caller through.
 */
public final class SmokeDeclaredGuards {

  private SmokeDeclaredGuards() {}

  /** Declares the guard of {@link ArchiveTools#purgeArchive}. */
  public interface Archive {
    @PreAuthorize("hasAuthority('PERM_smoke:write')")
    String purgeArchive();
  }

  /** Guarded by the interface method it implements. */
  @Component
  public static class ArchiveTools implements Archive {
    @Override
    @ClewTool(description = "Purges the archive")
    public String purgeArchive() {
      return "archive purged";
    }
  }

  /** Declares the guard of {@link LedgerTools#closeLedger}, two interfaces up. */
  public interface Ledger {
    @PreAuthorize("hasAuthority('PERM_smoke:write')")
    String closeLedger();
  }

  /** Adds nothing: {@link LedgerTools} inherits {@link Ledger}'s guard through it. */
  public interface AuditedLedger extends Ledger {}

  /** Guarded by an interface method it implements through another interface. */
  @Component
  public static class LedgerTools implements AuditedLedger {
    @Override
    @ClewTool(description = "Closes the ledger")
    public String closeLedger() {
      return "ledger closed";
    }
  }

  /**
   * Declares the guard of {@link VaultTools#sealVault}, on an interface no class names directly.
   */
  public interface Vault {
    @PreAuthorize("hasAuthority('PERM_smoke:write')")
    String sealVault();
  }

  /** Adds nothing: {@link VaultBase} implements it, and {@link VaultTools} extends that. */
  public interface AuditedVault extends Vault {}

  /** Implements {@link AuditedVault} and declares no handler method. */
  public abstract static class VaultBase implements AuditedVault {}

  /** Guarded by an interface method reached through its superclass's interface. */
  @Component
  public static class VaultTools extends VaultBase {
    @Override
    @ClewTool(name = "seal_vault", description = "Seals the vault")
    public String sealVault() {
      return "vault sealed";
    }
  }

  /** Declares the guard of {@link CacheTools#wipeCache}. */
  public abstract static class CacheBase {
    @Secured("PERM_smoke:write")
    public abstract String wipeCache();
  }

  /** Guarded by the superclass method it overrides. */
  @Component
  public static class CacheTools extends CacheBase {
    @Override
    @ClewTool(description = "Wipes the cache")
    public String wipeCache() {
      return "cache wiped";
    }
  }

  /** Guarded by its class: a role no token has. */
  @Component
  @RolesAllowed("AUDITOR")
  public static class AuditorTools {
    @ClewTool(description = "Exports the audit log")
    public String exportAudit() {
      return "audit exported";
    }
  }

  /** A guard on a superclass that declares no handler method: its subclasses inherit it. */
  @RolesAllowed("AUDITOR")
  public abstract static class AuditorsOnly {}

  /** Guarded by its superclass's class-level annotation. */
  @Component
  public static class ReportTools extends AuditorsOnly {
    @ClewTool(description = "Exports the report")
    public String exportReport() {
      return "report exported";
    }
  }

  /** A guard of the application's own, meta-annotated with {@code @PreAuthorize}. */
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @PreAuthorize("hasAuthority('PERM_smoke:write')")
  public @interface WritersOnly {}

  /** Guarded by a meta-annotation. */
  @Component
  public static class ShredTools {
    @WritersOnly
    @ClewTool(description = "Shreds the note")
    public String shredNote() {
      return "note shredded";
    }
  }
}
