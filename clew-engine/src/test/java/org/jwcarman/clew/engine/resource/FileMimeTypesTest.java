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

package org.jwcarman.clew.engine.resource;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class FileMimeTypesTest {

  @ParameterizedTest
  @CsvSource({
    "SKILL.md, true, text/markdown",
    "nested/inner/SKILL.md, true, text/markdown",
    "notes.md, true, text/markdown",
    "guide.markdown, true, text/markdown",
    "README.MD, true, text/markdown",
    "notes.txt, true, text/plain",
    "data.json, true, application/json",
    "config.yaml, true, application/yaml",
    "config.yml, true, application/yaml",
    "doc.xml, true, application/xml",
    "page.html, true, text/html",
    "page.htm, true, text/html",
    "style.css, true, text/css",
    "app.js, true, text/javascript",
    "app.mjs, true, text/javascript",
    "app.ts, true, text/x-typescript",
    "tool.py, true, text/x-python",
    "run.sh, true, text/x-shellscript",
    "Main.java, true, text/x-java",
    "rows.csv, true, text/csv",
    "logo.png, false, image/png",
    "LOGO.PNG, false, image/png",
    "photo.jpg, false, image/jpeg",
    "photo.jpeg, false, image/jpeg",
    "anim.gif, false, image/gif",
    "icon.svg, true, image/svg+xml",
    "manual.pdf, false, application/pdf",
    "photo.webp, false, image/webp",
    "Makefile, true, text/plain",
    "notes.unknown, true, text/plain",
    "dir.png/notes, true, text/plain",
    "data.bin, false, application/octet-stream",
    "blob, false, application/octet-stream",
    "json, true, text/plain",
    "refs/md, true, text/plain",
    "png, false, application/octet-stream"
  })
  void maps_a_path_to_its_mime_type(String path, boolean text, String expected) {
    assertThat(FileMimeTypes.of(path, text)).isEqualTo(expected);
  }
}
