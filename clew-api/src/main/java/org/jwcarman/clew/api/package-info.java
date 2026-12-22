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
/**
 * What a server author writes against: this package holds the types the features share, the
 * caller's identity and the base request contexts among them, and each feature has a package
 * beneath it.
 *
 * <p><strong>Public API.</strong> Together with {@code clew-model} these packages are clew's semver
 * contract: incompatible changes come only in a major version. What {@link ClewBeta} marks is the
 * exception: it may change between minor releases.
 */
package org.jwcarman.clew.api;
