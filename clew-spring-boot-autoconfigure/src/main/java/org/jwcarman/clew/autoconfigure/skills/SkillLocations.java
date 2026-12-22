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
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.jwcarman.clew.autoconfigure.skills.FoundSkill.Entry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.util.ClassUtils;
import org.springframework.util.ResourceUtils;
import org.springframework.util.StringUtils;

/**
 * Finds the skill folders under the locations of {@code clew.skills.locations}.
 *
 * <p>A skill is a folder holding a file listed as exactly {@code SKILL.md}; its files are every
 * file below it. Dot-prefixed files and folders are skipped while walking, symbolic links are
 * followed, and a link loop or a link to nothing fails. The default location, in any spelling,
 * serves only the application's own skills: roots inside a dependency jar are ignored with a
 * warning.
 */
public final class SkillLocations {

  /** The folder the default location names, from the classpath roots. */
  private static final String SKILLS_FOLDER = "skills/";

  /** The default value of {@code clew.skills.locations}. */
  public static final String DEFAULT = ResourceLoader.CLASSPATH_ALL_URL_PREFIX + SKILLS_FOLDER;

  private static final Logger LOG = LoggerFactory.getLogger(SkillLocations.class);

  private static final String SKILL_MD = "SKILL.md";

  private static final String CLASSPATH = ResourceUtils.CLASSPATH_URL_PREFIX;

  private static final String CLASSPATH_ALL = ResourceLoader.CLASSPATH_ALL_URL_PREFIX;

  /** A root inside an executable jar's or war's own classes, in either jar URL form. */
  private static final Pattern OWN_CLASSES =
      Pattern.compile("jar:[^!]*!/?(BOOT|WEB)-INF/classes[/!].*");

  private final ResourcePatternResolver resolver;

  /** The classpath roots the application's classes were loaded from, spelled as URLs. */
  private final List<String> applicationRoots;

  /**
   * Creates a finder over a resolver's classpath.
   *
   * @param resolver resolves the locations and lists their files
   * @param applicationClasses the application's main classes, as {@link #applicationClasses} finds
   *     them; the jar holding one counts as the application's own under the default location
   */
  public SkillLocations(ResourcePatternResolver resolver, List<Class<?>> applicationClasses) {
    this.resolver = resolver;
    this.applicationRoots = applicationClasses.stream().flatMap(SkillLocations::rootOf).toList();
  }

  /**
   * The classes of the {@code @SpringBootConfiguration} beans: the application's main class, which
   * {@code @SpringBootApplication} marks. Bean definitions are read without initialising a {@code
   * FactoryBean}, since this runs while the context is still being built.
   */
  public static List<Class<?>> applicationClasses(ListableBeanFactory beans) {
    return Arrays.stream(beans.getBeanDefinitionNames())
        .filter(
            name -> beans.findAnnotationOnBean(name, SpringBootConfiguration.class, false) != null)
        .map(name -> beans.getType(name, false))
        .filter(Objects::nonNull)
        .<Class<?>>map(ClassUtils::getUserClass)
        .toList();
  }

  /**
   * The classpath root a class was loaded from, as the URL of its class file less the file's path:
   * {@code jar:file:/app/app.jar!/} for a plain jar. A native image has no class files, so there is
   * none; its roots are {@code resource:} ones, all accepted, since the image cannot tell which jar
   * a resource came from (clew's hints add only the application's own skills).
   */
  private static Stream<String> rootOf(Class<?> type) {
    String classFile =
        ClassUtils.convertClassNameToResourcePath(type.getName()) + ClassUtils.CLASS_FILE_SUFFIX;
    URL url = type.getResource("/" + classFile);
    if (url == null) {
      return Stream.empty();
    }
    String spelled = url.toString();
    return Stream.of(spelled.substring(0, spelled.length() - classFile.length()));
  }

  /**
   * Normalises a location: adds a missing trailing {@code /} and drops a leading {@code /} after a
   * {@code classpath:} or {@code classpath*:} prefix.
   */
  public static String normalise(String location) {
    String prefix = prefixOf(location);
    String path = location.substring(prefix.length());
    if (isClasspath(prefix)) {
      while (path.startsWith("/")) {
        path = path.substring(1);
      }
    }
    return prefix + (path.endsWith("/") ? path : path + "/");
  }

  /** Whether a normalised location is the default, to which the jar rule applies. */
  public static boolean isDefault(String normalised) {
    return normalised.equals(CLASSPATH + SKILLS_FOLDER)
        || normalised.equals(CLASSPATH_ALL + SKILLS_FOLDER);
  }

  /**
   * Whether a root belongs to the application itself: a directory, an executable jar's {@code
   * BOOT-INF/classes} or war's {@code WEB-INF/classes}, the jar holding the application's main
   * class, or a native image's resources. Any other jar root is a dependency's.
   */
  public boolean isApplicationRoot(String rootUrl) {
    return rootUrl.startsWith(ResourceUtils.FILE_URL_PREFIX)
        || rootUrl.startsWith("resource:")
        || OWN_CLASSES.matcher(rootUrl).matches()
        || applicationRoots.stream().anyMatch(rootUrl::startsWith);
  }

  /** Finds the skills under every location, in order. */
  public List<FoundSkill> find(List<String> locations) {
    List<FoundSkill> found = new ArrayList<>();
    for (String location : locations) {
      found.addAll(find(location));
    }
    return List.copyOf(found);
  }

  private List<FoundSkill> find(String location) {
    if (prefixOf(location).isEmpty() && !ResourceUtils.isUrl(location)) {
      throw new IllegalStateException(
          "clew.skills.locations: '"
              + location
              + "' has no prefix; start it with classpath*:, classpath: or file:");
    }
    String normalised = normalise(location);
    String prefix = prefixOf(normalised);
    String classpathRoot = isClasspath(prefix) ? normalised.substring(prefix.length()) : null;
    List<Resource> roots = existing(normalised);
    if (roots.isEmpty()) {
      if (isDefault(normalised)) {
        return List.of();
      }
      throw new IllegalStateException(
          "clew.skills.locations: '"
              + location
              + "' does not exist; create it or remove it from the list"
              + (classpathRoot == null
                  ? ""
                  : " (a jar built without directory entries cannot be found this way)"));
    }
    List<FoundSkill> found = new ArrayList<>();
    boolean walked = false;
    for (Resource root : roots) {
      String rootUrl = urlOf(root);
      if (isDefault(normalised) && !isApplicationRoot(rootUrl)) {
        warnIgnored(rootUrl);
      } else {
        walked = true;
        found.addAll(skillsUnder(location, classpathRoot, root, rootUrl));
      }
    }
    if (walked && found.isEmpty()) {
      LOG.warn("clew.skills.locations: '{}' holds no skills", location);
    }
    return found;
  }

  private static void warnIgnored(String rootUrl) {
    if (LOG.isWarnEnabled()) {
      LOG.warn(
          "Ignoring the skills in {}: the default location {} serves only the application's own"
              + " skills; to serve a library's skills, move them out of skills/ into a folder of"
              + " the library's own and list that folder in clew.skills.locations",
          jarOf(rootUrl),
          DEFAULT);
    }
  }

  /** The skills below one root of {@code location}. */
  private List<FoundSkill> skillsUnder(
      String location, String classpathRoot, Resource root, String rootUrl) {
    Map<String, Resource> files =
        rootUrl.startsWith(ResourceUtils.FILE_URL_PREFIX)
            ? walkFiles(location, root)
            : walkJar(rootUrl);
    return skillsIn(rootUrl, classpathRoot, files);
  }

  private List<Resource> existing(String normalised) {
    try {
      return Arrays.stream(resolver.getResources(normalised)).filter(Resource::exists).toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Every file below a directory root by its {@code /}-joined path, dot-entries skipped. */
  private static Map<String, Resource> walkFiles(String location, Resource root) {
    Map<String, Resource> files = new TreeMap<>();
    try {
      Path dir = root.getFile().toPath();
      Files.walkFileTree(
          dir,
          EnumSet.of(FileVisitOption.FOLLOW_LINKS),
          Integer.MAX_VALUE,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attrs) {
              return !folder.equals(dir) && isHidden(folder)
                  ? FileVisitResult.SKIP_SUBTREE
                  : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              if (isHidden(file)) {
                return FileVisitResult.CONTINUE;
              }
              // Links are followed, so a link's own attributes mean its target does not exist.
              if (attrs.isSymbolicLink()) {
                throw new IllegalStateException(
                    "clew.skills.locations: '"
                        + location
                        + "' has a symbolic link at "
                        + file
                        + " whose target does not exist; fix the link or remove it");
              }
              files.put(relative(dir, file), new FileSystemResource(file));
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
              if (isHidden(file)) {
                return FileVisitResult.CONTINUE;
              }
              if (e instanceof FileSystemLoopException) {
                throw new IllegalStateException(
                    "clew.skills.locations: '"
                        + location
                        + "' has a symbolic link loop at "
                        + file
                        + "; remove the link");
              }
              throw e;
            }
          });
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return files;
  }

  /**
   * Every file below a jar or native-image root by its entry name, decoded once from the URL;
   * folder entries and dot-entries are dropped.
   */
  private Map<String, Resource> walkJar(String rootUrl) {
    Map<String, Resource> files = new TreeMap<>();
    try {
      for (Resource resource : resolver.getResources(rootUrl + "**")) {
        String url = urlOf(resource);
        if (!isFolder(url, resource)) {
          String path =
              StringUtils.uriDecode(url.substring(rootUrl.length()), StandardCharsets.UTF_8);
          if (Arrays.stream(path.split("/")).noneMatch(name -> name.startsWith("."))) {
            files.put(path, resource);
          }
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return files;
  }

  /**
   * Whether a listed entry is a folder: a jar's folder URL ends in {@code /}, but a native image
   * lists its resources as file-system paths, whose folders have no trailing {@code /}.
   */
  private static boolean isFolder(String url, Resource resource) {
    return url.endsWith("/")
        || (resource instanceof FileSystemResource path && Files.isDirectory(path.getFilePath()));
  }

  /**
   * Groups a root's files into skills, warning about each file no skill holds: one named {@code
   * SKILL.md} in another case says to rename it. Inside a skill, such a file is ordinary content.
   */
  private static List<FoundSkill> skillsIn(
      String rootUrl, String classpathRoot, Map<String, Resource> files) {
    SortedSet<String> folders = new TreeSet<>();
    files.keySet().stream()
        .filter(path -> nameOf(path).equals(SKILL_MD))
        .forEach(path -> folders.add(parentOf(path)));
    files.keySet().stream()
        .filter(path -> folders.stream().noneMatch(path::startsWith))
        .forEach(path -> warnUnowned(rootUrl, path));
    return folders.stream()
        .map(folder ->
            new FoundSkill(
                folder.isEmpty() ? "" : folder.substring(0, folder.length() - 1),
                rootUrl + folder,
                files.entrySet().stream()
                    .filter(file -> file.getKey().startsWith(folder))
                    .map(file ->
                        new Entry(
                            file.getKey().substring(folder.length()),
                            file.getValue(),
                            classpathRoot == null ? null : classpathRoot + file.getKey()))
                    .toList()))
        .toList();
  }

  private static void warnUnowned(String rootUrl, String path) {
    String name = nameOf(path);
    if (name.equalsIgnoreCase(SKILL_MD)) {
      String parent = parentOf(path);
      LOG.warn("{}{} holds {}, not SKILL.md; rename it to serve the skill", rootUrl, parent, name);
    } else {
      LOG.warn(
          "{}{} belongs to no skill (no SKILL.md above it); move it into a skill folder or remove it",
          rootUrl,
          path);
    }
  }

  /** The last segment of a path. */
  private static String nameOf(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  /** The folder part of a path, with its trailing {@code /}, or empty at the root. */
  private static String parentOf(String path) {
    return path.substring(0, path.lastIndexOf('/') + 1);
  }

  private static String relative(Path dir, Path file) {
    return StreamSupport.stream(dir.relativize(file).spliterator(), false)
        .map(Path::toString)
        .collect(Collectors.joining("/"));
  }

  private static boolean isHidden(Path path) {
    return path.getFileName().toString().startsWith(".");
  }

  /** The jar of a jar root: its URL without {@code jar:} and the path inside it. */
  private static String jarOf(String rootUrl) {
    String jar =
        rootUrl.startsWith(ResourceUtils.JAR_URL_PREFIX)
            ? rootUrl.substring(ResourceUtils.JAR_URL_PREFIX.length())
            : rootUrl;
    int separator = jar.lastIndexOf(ResourceUtils.JAR_URL_SEPARATOR);
    return separator < 0 ? jar : jar.substring(0, separator);
  }

  private static String urlOf(Resource resource) {
    try {
      return resource.getURL().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String prefixOf(String location) {
    if (location.startsWith(CLASSPATH_ALL)) {
      return CLASSPATH_ALL;
    }
    return location.startsWith(CLASSPATH) ? CLASSPATH : "";
  }

  private static boolean isClasspath(String prefix) {
    return !prefix.isEmpty();
  }
}
