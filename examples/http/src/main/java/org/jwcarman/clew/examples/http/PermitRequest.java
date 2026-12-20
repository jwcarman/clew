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

package org.jwcarman.clew.examples.http;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;

/**
 * The form {@code request_permit} shows. Each component becomes a field: {@code @ClewParam} gives
 * it a title and a description, and the Jakarta annotations become its limits.
 */
public record PermitRequest(
    @Schema(title = "Trailhead", description = "Where the hike starts") String trailhead,
    @Schema(title = "Party size", description = "How many people are hiking") @Min(1) @Max(12)
        int partySize,
    @Schema(title = "Date", description = "The day of the hike") LocalDate date) {}
