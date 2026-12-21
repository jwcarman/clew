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

package org.jwcarman.clew.examples.everything;

import org.jwcarman.clew.examples.everything.ExpeditionTools.Expedition;
import org.jwcarman.clew.examples.everything.Labyrinth.MapView;
import org.jwcarman.clew.examples.everything.LabyrinthTools.Snag;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

/**
 * What a native image needs that AOT cannot see: the types handlers name only in their bodies (the
 * elicited form, the error details and the map view {@code show_map} builds; every step result is a
 * {@code String}), and the map PNG.
 */
@Configuration(proxyBeanMethods = false)
@RegisterReflectionForBinding({Expedition.class, Snag.class, MapView.class})
@ImportRuntimeHints(NativeHints.class)
public class NativeHints implements RuntimeHintsRegistrar {

  /** Puts {@code labyrinth/map.png} in the image. */
  @Override
  public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    hints.resources().registerPattern("labyrinth/map.png");
  }
}
