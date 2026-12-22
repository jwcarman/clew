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
package org.jwcarman.clew.autoconfigure.events;

import java.util.List;
import java.util.stream.Stream;
import org.jwcarman.clew.api.event.ClewEvent;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;

/**
 * Finds the types with {@code @ClewEvent} in the application's auto-configuration packages, as
 * Spring Boot finds JPA entities. A type that is not a record is found too, so that the catalog can
 * refuse it.
 */
public final class EventRecordScanner {

  private EventRecordScanner() {}

  /**
   * Returns the application's event types, in name order: the ones {@linkplain RecordedEvents
   * recorded} at build time when the application runs from AOT-generated code.
   */
  public static List<Class<?>> scan(ConfigurableListableBeanFactory beanFactory) {
    ClassLoader loader = beanFactory.getBeanClassLoader();
    return names(beanFactory, loader)
        .distinct()
        .sorted()
        .<Class<?>>map(name -> ClassUtils.resolveClassName(name, loader))
        .toList();
  }

  private static Stream<String> names(
      ConfigurableListableBeanFactory beanFactory, ClassLoader loader) {
    if (beanFactory.containsBean(RecordedEvents.BEAN_NAME)) {
      return beanFactory
          .getBean(RecordedEvents.BEAN_NAME, RecordedEvents.class)
          .classNames()
          .stream();
    }
    if (AotDetector.useGeneratedArtifacts() || !AutoConfigurationPackages.has(beanFactory)) {
      return Stream.empty();
    }
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false) {
          @Override
          protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
            return true;
          }
        };
    scanner.setResourceLoader(new DefaultResourceLoader(loader));
    scanner.addIncludeFilter(new AnnotationTypeFilter(ClewEvent.class, false, false));
    return AutoConfigurationPackages.get(beanFactory).stream()
        .flatMap(basePackage -> scanner.findCandidateComponents(basePackage).stream())
        .map(BeanDefinition::getBeanClassName);
  }
}
