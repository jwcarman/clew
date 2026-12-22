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

package org.jwcarman.clew.examples.skills;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/**
 * What {@code find_trails} filters by; every field is optional. Each description tells the model
 * what to send. The Jakarta annotations become keywords in the tool's input schema, and clew
 * rejects an argument that breaks them.
 */
public record TrailQuery(
    @Schema(description = "Only trails in this region, such as Blue Ridge") @Size(max = 40)
        @Nullable String region,
    @Schema(description = "Only trails no longer than this, in miles") @Positive @Max(30)
        @Nullable Integer maxMiles,
    @Schema(description = "Only trails of this difficulty") @Nullable Difficulty difficulty) {}
