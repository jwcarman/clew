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

package org.jwcarman.clew.autoconfigure.skills;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.autoconfigure.skills.FoundSkill.Entry;
import org.jwcarman.clew.engine.skill.SkillCatalog;
import org.jwcarman.clew.engine.skill.SkillFile;
import org.jwcarman.clew.engine.skill.SkillSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;

/**
 * Loads the skills under {@code clew.skills.locations} into a {@link SkillCatalog}: finds each
 * skill folder, reads every file's bytes once (a nested skill's files too), parses each {@code
 * SKILL.md}'s frontmatter from those bytes, and hands the same bytes to the catalog, which checks
 * the skill rules.
 */
public final class SkillLoader {

  private static final Logger LOG = LoggerFactory.getLogger(SkillLoader.class);

  private static final String SKILL_MD = "SKILL.md";

  private final List<String> locations;

  private final Duration ttl;

  private final SkillLocations finder;

  public SkillLoader(
      List<String> locations,
      Duration ttl,
      ResourcePatternResolver resolver,
      List<Class<?>> applicationClasses) {
    this.locations = List.copyOf(locations);
    this.ttl = ttl;
    this.finder = new SkillLocations(resolver, applicationClasses);
  }

  /**
   * Finds, reads and checks every skill.
   *
   * @throws IllegalStateException if a skill cannot be served, naming its origin
   */
  public SkillCatalog load() {
    List<SkillSource> sources = new ArrayList<>();
    // A nested skill's files are also its outer skill's: each is read once, by URL, so the bytes a
    // nested skill's frontmatter is parsed from are the bytes the outer skill serves.
    Map<String, byte[]> contents = new HashMap<>();
    for (FoundSkill skill : finder.find(locations)) {
      sources.add(read(skill, contents));
    }
    SkillCatalog catalog = SkillCatalog.of(sources, ttl);
    // Logged once the catalog has checked every path, so no author's file name reaches the log.
    sources.forEach(source -> LOG.info("Skill '{}' from {}", source.path(), source.origin()));
    return catalog;
  }

  private static SkillSource read(FoundSkill skill, Map<String, byte[]> contents) {
    if (skill.path().isEmpty()) {
      throw new IllegalStateException(
          skill.origin() + " holds SKILL.md at its root; put the skill in a folder named after it");
    }
    String skillMdFile = skill.origin() + SKILL_MD;
    List<SkillFile> files = new ArrayList<>();
    Map<String, Object> frontmatter = Map.of();
    for (Entry entry : skill.files()) {
      byte[] content =
          contents.computeIfAbsent(skill.origin() + entry.path(), url -> bytesOf(entry.resource()));
      if (entry.path().equals(SKILL_MD)) {
        frontmatter = SkillFrontmatter.parse(decode(content, skillMdFile), skillMdFile);
      }
      files.add(new SkillFile(entry.path(), content));
    }
    return new SkillSource(skill.path(), frontmatter, files, skill.origin());
  }

  private static String decode(byte[] content, String file) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(content))
          .toString();
    } catch (CharacterCodingException e) {
      throw new IllegalStateException(file + " is not valid UTF-8; save it as UTF-8", e);
    }
  }

  private static byte[] bytesOf(Resource resource) {
    try (InputStream in = resource.getInputStream()) {
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
