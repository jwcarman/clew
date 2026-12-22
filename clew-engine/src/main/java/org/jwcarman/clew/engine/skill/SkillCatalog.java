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

package org.jwcarman.clew.engine.skill;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.StaticResource;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.skill.Skill;
import org.jwcarman.clew.model.skill.SkillResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The skills a server serves, built once at startup: each skill's manifest, each file's descriptor
 * and read result, and each folder's children. Nothing is computed per request.
 */
public final class SkillCatalog {

  private static final String SCHEME = "skill://";
  private static final String SKILL_MD = "SKILL.md";
  private static final String DIRECTORY = "inode/directory";
  private static final String NAME = "name";
  private static final String DESCRIPTION = "description";

  private static final JsonMapper WIRE = JsonRpcCodec.wireMapper();

  private static final SkillCatalog NONE =
      new SkillCatalog(List.of(), Map.of(), List.of(), Map.of(), 0L);

  private final List<Skill> skills;
  private final Map<String, Skill> skillsByUri;
  private final List<String> paths;
  private final List<StaticResource> files;
  private final Map<String, List<Resource>> directories;
  private final long ttlMs;

  private SkillCatalog(
      List<String> paths,
      Map<String, Skill> skillsByUri,
      List<StaticResource> files,
      Map<String, List<Resource>> directories,
      long ttlMs) {
    this.paths = paths;
    this.skillsByUri = skillsByUri;
    this.skills = List.copyOf(skillsByUri.values());
    this.files = files;
    this.directories = directories;
    this.ttlMs = ttlMs;
  }

  /** Returns a catalog with no skills. */
  public static SkillCatalog none() {
    return NONE;
  }

  /**
   * Checks the sources against the skill rules, then builds the catalog.
   *
   * @param sources every skill found at startup
   * @param ttl how long a client may cache a skill result or a skill file
   * @throws IllegalStateException naming the first rule a source breaks
   */
  public static SkillCatalog of(List<SkillSource> sources, Duration ttl) {
    SkillRules.check(sources);
    long ttlMs = ttl.toMillis();
    List<SkillSource> ordered =
        sources.stream().sorted(Comparator.comparing(SkillSource::path)).toList();
    Map<String, SkillSource> byPath = new LinkedHashMap<>();
    ordered.forEach(source -> byPath.put(source.path(), source));

    // Every distinct file, by URI. A nested skill's files are also its outer skill's; the first
    // seen, the outer skill's (as paths sort), is the one served and digested in both manifests.
    Map<String, FileEntry> filesByUri = new TreeMap<>();
    Map<String, List<FileEntry>> manifests = new LinkedHashMap<>();
    for (SkillSource source : ordered) {
      List<FileEntry> manifest = new ArrayList<>();
      for (SkillFile file : source.files()) {
        String uri = SCHEME + source.path() + "/" + file.path();
        manifest.add(filesByUri.computeIfAbsent(uri, key -> FileEntry.of(key, file, byPath)));
      }
      manifest.sort(Comparator.comparing(FileEntry::uri));
      manifests.put(source.path(), manifest);
    }

    Map<String, Skill> skillsByUri = new LinkedHashMap<>();
    for (SkillSource source : ordered) {
      String uri = skillMdUri(source.path());
      List<SkillResource> resources =
          manifests.get(source.path()).stream().map(FileEntry::manifestEntry).toList();
      skillsByUri.put(uri, new Skill(uri, WIRE.valueToTree(source.frontmatter()), resources, null));
    }

    List<StaticResource> statics = new ArrayList<>();
    Map<String, TreeMap<String, Resource>> children = new TreeMap<>();
    for (FileEntry entry : filesByUri.values()) {
      ReadResourceResult read =
          ReadResourceResult.of(entry.contents())
              .withCacheScope(CacheScope.PUBLIC)
              .withTtlMs(ttlMs);
      statics.add(new StaticResource(entry.descriptor(), () -> read, false, false));
      addToFolders(children, entry.uri(), entry.descriptor());
    }

    Map<String, List<Resource>> directories = new LinkedHashMap<>();
    children.forEach((uri, list) -> directories.put(uri, List.copyOf(list.values())));
    return new SkillCatalog(
        List.copyOf(byPath.keySet()),
        Collections.unmodifiableMap(skillsByUri),
        List.copyOf(statics),
        Collections.unmodifiableMap(directories),
        ttlMs);
  }

  /**
   * Adds {@code descriptor} to its parent folder, and each folder to its own parent, up to the
   * folder just below {@code skill://}.
   */
  private static void addToFolders(
      Map<String, TreeMap<String, Resource>> children, String uri, Resource descriptor) {
    String child = uri;
    Resource childDescriptor = descriptor;
    for (int slash = child.lastIndexOf('/');
        slash > SCHEME.length();
        slash = child.lastIndexOf('/')) {
      String folder = child.substring(0, slash);
      TreeMap<String, Resource> listing = children.computeIfAbsent(folder, key -> new TreeMap<>());
      if (listing.putIfAbsent(child, childDescriptor) != null) {
        return;
      }
      child = folder;
      childDescriptor =
          new Resource(folder, lastSegment(folder), null, null, DIRECTORY, null, null, null, null);
    }
  }

  /** Whether there are no skills. */
  public boolean isEmpty() {
    return skills.isEmpty();
  }

  /** Returns every skill, in skill-path order. */
  public List<Skill> list() {
    return skills;
  }

  /** Returns every skill path, in the order of {@link #list()}. */
  public List<String> paths() {
    return paths;
  }

  /** Returns the skill whose {@code SKILL.md} is at exactly {@code uri}, or empty. */
  public Optional<Skill> get(String uri) {
    return Optional.ofNullable(skillsByUri.get(uri));
  }

  /**
   * Returns every direct child of the folder at {@code uri}, sorted by URI: a file as its
   * descriptor, a subfolder as an {@code inode/directory} resource. Empty when {@code uri} is not a
   * folder holding a served file at some depth.
   */
  public Optional<List<Resource>> directory(String uri) {
    return Optional.ofNullable(directories.get(uri));
  }

  /**
   * Returns every folder holding a served file at some depth, by URI, each with its direct children
   * as {@link #directory} returns them.
   */
  public Map<String, List<Resource>> directories() {
    return directories;
  }

  /** Returns how long, in milliseconds, a client may cache a skill result or a skill file. */
  public long ttlMs() {
    return ttlMs;
  }

  /** Registers every skill file as an unlisted static resource, once per distinct URI. */
  public void registerFiles(ResourceRegistry resources) {
    files.forEach(resources::register);
  }

  /** Returns {@code sha256:} and the 64 lowercase hex digits of the SHA-256 of {@code content}. */
  static String digest(byte[] content) {
    try {
      return "sha256:"
          + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform must support SHA-256 (MessageDigest's javadoc).
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  private static String skillMdUri(String path) {
    return SCHEME + path + "/" + SKILL_MD;
  }

  private static String lastSegment(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  /** One served file: its manifest entry, descriptor and contents. */
  private record FileEntry(
      String uri, SkillResource manifestEntry, Resource descriptor, ResourceContents contents) {

    static FileEntry of(String uri, SkillFile file, Map<String, SkillSource> byPath) {
      byte[] content = file.content();
      String text = decode(content);
      String mimeType = SkillMimeTypes.of(file.path(), text != null);
      ResourceContents contents =
          text != null
              ? new TextResourceContents(uri, mimeType, text, null)
              : new BlobResourceContents(
                  uri, mimeType, Base64.getEncoder().encodeToString(content), null);
      String name = lastSegment(uri);
      String description = null;
      SkillSource owner = owner(uri, byPath);
      if (owner != null) {
        name = (String) owner.frontmatter().get(NAME);
        description = (String) owner.frontmatter().get(DESCRIPTION);
      }
      long size = content.length;
      return new FileEntry(
          uri,
          new SkillResource(uri, digest(content), size),
          new Resource(uri, name, null, description, mimeType, null, size, null, null),
          contents);
    }

    /** Returns the skill whose own {@code SKILL.md} is at {@code uri}, or null. */
    private static SkillSource owner(String uri, Map<String, SkillSource> byPath) {
      String suffix = "/" + SKILL_MD;
      if (!uri.endsWith(suffix)) {
        return null;
      }
      return byPath.get(uri.substring(SCHEME.length(), uri.length() - suffix.length()));
    }

    /** Decodes {@code content} as strict UTF-8, or returns null if it is not valid UTF-8. */
    private static String decode(byte[] content) {
      CharsetDecoder decoder =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT);
      try {
        return decoder.decode(ByteBuffer.wrap(content)).toString();
      } catch (CharacterCodingException _) {
        return null;
      }
    }
  }
}
