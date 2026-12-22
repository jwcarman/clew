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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.skill.GetSkillResult;
import org.jwcarman.clew.model.skill.ListSkillsResult;
import org.jwcarman.clew.model.skill.ReadResourceDirectoryResult;
import org.jwcarman.clew.model.skill.Skill;
import org.jwcarman.clew.model.skill.SkillResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The Skills extension's methods: {@code skills/list}, {@code skills/get} and {@code
 * resources/directory/read}. Every answer is a result of the catalog, built once; nothing is
 * computed per request.
 */
public final class SkillHandlers {

  private static final String SCHEME = "skill://";
  private static final String CURSOR = "cursor";
  private static final String URI = "uri";
  private static final String INVALID_CURSOR = "Invalid cursor";

  private final SkillCatalog skills;
  private final ObjectMapper wire;

  /** Creates the handlers over {@code skills}; {@code wire} writes the results. */
  public SkillHandlers(SkillCatalog skills, ObjectMapper wire) {
    this.skills = Objects.requireNonNull(skills, "skills");
    this.wire = Objects.requireNonNull(wire, "wire");
  }

  /**
   * Registers {@code skills/list}, {@code skills/get} and {@code resources/directory/read}, or
   * nothing when the catalog has no skills, so such a server answers them with method not found.
   *
   * <p>Every result is built here, once, and keyed by the catalog's own URIs, so a lookup matches a
   * URI exactly: none is normalised or decoded. One result node is handed to every request for the
   * same answer. Nothing downstream mutates a result node (the codec only wraps it), so sharing is
   * safe; keep it that way or deep-copy per request.
   */
  public void registerWith(MethodRegistry registry) {
    if (skills.isEmpty()) {
      return;
    }
    long ttlMs = skills.ttlMs();
    JsonNode listResult =
        wire.valueToTree(
            new ListSkillsResult(
                null, ResultType.COMPLETE, ttlMs, CacheScope.PUBLIC, skills.list(), null));
    Map<String, JsonNode> getResults = new HashMap<>();
    Map<String, JsonNode> directoryResults = new HashMap<>();
    for (Skill skill : skills.list()) {
      getResults.put(
          skill.uri(),
          wire.valueToTree(
              new GetSkillResult(null, ResultType.COMPLETE, ttlMs, CacheScope.PUBLIC, skill)));
      for (SkillResource file : skill.resources()) {
        putDirectoryResults(directoryResults, file.uri(), ttlMs);
      }
    }
    registry.register(
        "skills/list",
        (params, ctx, sink) -> {
          if (params != null && params.has(CURSOR)) {
            throw new JsonRpcException.InvalidParams(INVALID_CURSOR);
          }
          return listResult;
        });
    registry.register(
        "skills/get",
        (params, ctx, sink) -> {
          String uri = uri(params, "skills/get requires a skill uri");
          return Optional.ofNullable(getResults.get(uri))
              .orElseThrow(() ->
                  new JsonRpcException.InvalidParams(
                      "No skill is served at " + LogSafe.clientString(uri)));
        });
    registry.register(
        "resources/directory/read",
        (params, ctx, sink) -> {
          String uri = uri(params, "resources/directory/read requires a directory uri");
          if (params.has(CURSOR)) {
            throw new JsonRpcException.InvalidParams(INVALID_CURSOR);
          }
          return Optional.ofNullable(directoryResults.get(uri))
              .orElseThrow(() ->
                  new JsonRpcException.InvalidParams(
                      LogSafe.clientString(uri) + " is not a directory resource"));
        });
  }

  /**
   * Puts the {@code resources/directory/read} result of each folder holding the file at {@code
   * uri}, innermost first, stopping at the first folder already put: its outer folders are put too.
   */
  private void putDirectoryResults(Map<String, JsonNode> results, String uri, long ttlMs) {
    for (String folder : folders(uri)) {
      if (results.containsKey(folder)) {
        return;
      }
      List<Resource> children = skills.directory(folder).orElseThrow();
      results.put(
          folder,
          wire.valueToTree(
              new ReadResourceDirectoryResult(
                  null, ResultType.COMPLETE, ttlMs, CacheScope.PUBLIC, children, null)));
    }
  }

  /**
   * Returns each folder holding the file at {@code uri}, innermost first, up to the folder just
   * below {@code skill://}, as {@link SkillCatalog#directory} names them.
   */
  private static List<String> folders(String uri) {
    List<String> folders = new ArrayList<>();
    for (int slash = uri.lastIndexOf('/');
        slash > SCHEME.length();
        slash = uri.lastIndexOf('/', slash - 1)) {
      folders.add(uri.substring(0, slash));
    }
    return folders;
  }

  /**
   * Returns the string {@code uri} of {@code params}.
   *
   * @throws JsonRpcException.InvalidParams {@code message}, if {@code params} is not an object or
   *     its {@code uri} is absent or not a string
   */
  private static String uri(JsonNode params, String message) {
    JsonNode uri = params != null && params.isObject() ? params.get(URI) : null;
    if (uri == null || !uri.isString()) {
      throw new JsonRpcException.InvalidParams(message);
    }
    return uri.asString();
  }
}
