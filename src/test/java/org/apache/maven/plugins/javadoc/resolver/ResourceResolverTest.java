/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.plugins.javadoc.resolver;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.codehaus.plexus.archiver.zip.ZipUnArchiver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceResolverTest {

    @Test
    void unpackLeavesOutSymbolicLinks(@TempDir Path tempDir) throws Exception {
        Path other = Files.write(tempDir.resolve("other.txt"), new byte[] {1});
        Path zip = tempDir.resolve("resources.jar");
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip)) {
            ZipArchiveEntry file = new ZipArchiveEntry("doc-files/a.txt");
            out.putArchiveEntry(file);
            out.write(1);
            out.closeArchiveEntry();
            ZipArchiveEntry link = new ZipArchiveEntry("doc-files/link.txt");
            link.setUnixMode(UnixStat.LINK_FLAG | UnixStat.DEFAULT_LINK_PERM);
            out.putArchiveEntry(link);
            out.write(other.toString().getBytes(StandardCharsets.UTF_8));
            out.closeArchiveEntry();
        }
        Path directory = Files.createDirectory(tempDir.resolve("out"));

        ResourceResolver.unpack(new ZipUnArchiver(), zip.toFile(), directory.toFile());

        assertTrue(Files.isRegularFile(directory.resolve("doc-files/a.txt")));
        assertFalse(Files.exists(directory.resolve("doc-files/link.txt"), LinkOption.NOFOLLOW_LINKS));
    }
}
