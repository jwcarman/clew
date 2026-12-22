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

package org.jwcarman.clew.autoconfigure.aot;

import java.util.List;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.autoconfigure.skills.FoundSkill;
import org.jwcarman.clew.autoconfigure.skills.SkillLocations;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Registers, at build time, a resource hint for each skill file under the {@code classpath:} and
 * {@code classpath*:} locations of {@code clew.skills.locations}, so a native image holds exactly
 * the files the skills catalog serves.
 *
 * <p>The skills are found as at run time, by {@link SkillLocations} with the same jar rule: the
 * default location hints only the application's own skills, never a dependency jar's. Each file is
 * registered by its exact path from the classpath root, never by a pattern over its folder, so a
 * file beside the skills is not swept into the image. {@code file:} locations are read from the
 * filesystem at startup and get no hints.
 *
 * <p>A hint is a glob, so a file whose name holds {@code *} (which the file-name rule allows) also
 * matches its siblings that fit the glob. Those siblings are files of the same skill folder, which
 * the catalog serves anyway, so the wider match adds nothing a skill does not already expose.
 */
final class ClewSkillsAotProcessor implements BeanFactoryInitializationAotProcessor {

  @Override
  public BeanFactoryInitializationAotContribution processAheadOfTime(
      ConfigurableListableBeanFactory beanFactory) {
    Environment environment =
        beanFactory.getBean(
            ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME, Environment.class);
    ClewProperties.Skills skills =
        Binder.get(environment).bindOrCreate("clew.skills", ClewProperties.Skills.class);
    List<String> classpathLocations =
        skills.locations().stream()
            .filter(location ->
                location.startsWith(ResourceLoader.CLASSPATH_URL_PREFIX)
                    || location.startsWith(ResourceLoader.CLASSPATH_ALL_URL_PREFIX))
            .toList();
    List<String> paths =
        new SkillLocations(
                new PathMatchingResourcePatternResolver(beanFactory.getBeanClassLoader()),
                SkillLocations.applicationClasses(beanFactory))
            .find(classpathLocations).stream()
                .map(FoundSkill::files)
                .flatMap(List::stream)
                .map(FoundSkill.Entry::classpathPath)
                .distinct()
                .toList();
    if (paths.isEmpty()) {
      return null;
    }
    return (generationContext, code) ->
        paths.forEach(
            path -> generationContext.getRuntimeHints().resources().registerPattern(path));
  }
}
