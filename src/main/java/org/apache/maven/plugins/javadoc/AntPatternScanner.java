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
package org.apache.maven.plugins.javadoc;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.StringTokenizer;
import java.util.regex.Pattern;

/**
 * Finds the files and directories under a base directory that match Ant-style include patterns and no exclude
 * pattern, with the rules of plexus-utils {@code DirectoryScanner} (case-sensitive, symbolic links followed):
 * <ul>
 * <li>{@code *} matches any characters and {@code ?} one character within a path segment, and a {@code **} segment
 * matches zero or more segments;</li>
 * <li>{@code /} and {@code \} both separate segments, and a pattern that ends with a separator gets {@code **}
 * appended;</li>
 * <li>{@code %regex[...]} holds a regular expression matched against the whole relative path, with the platform
 * separator, and {@code %ant[...]} an Ant pattern;</li>
 * <li>no includes means {@code **}, and the base directory itself is listed as {@code ""} when it matches.</li>
 * </ul>
 * Paths are relative to the base directory and use the platform separator, in the order the file system lists them.
 */
final class AntPatternScanner {

    /**
     * The plexus-utils 4.1.0 {@code AbstractScanner.DEFAULTEXCLUDES}: temporary files and version control metadata.
     */
    static final List<String> DEFAULT_EXCLUDES = Collections.unmodifiableList(Arrays.asList(
            "**/*~",
            "**/#*#",
            "**/.#*",
            "**/%*%",
            "**/._*",
            "**/CVS",
            "**/CVS/**",
            "**/RCS",
            "**/RCS/**",
            "**/SCCS",
            "**/SCCS/**",
            "**/vssver.scc",
            "**/project.pj",
            "**/.svn",
            "**/.svn/**",
            "**/.arch-ids",
            "**/.arch-ids/**",
            "**/.bzr",
            "**/.bzr/**",
            "**/.MySCMServerInfo",
            "**/.DS_Store",
            "**/.metadata",
            "**/.metadata/**",
            "**/.hg",
            "**/.hg/**",
            "**/.git",
            "**/.git/**",
            "**/BitKeeper",
            "**/BitKeeper/**",
            "**/ChangeSet",
            "**/ChangeSet/**",
            "**/_darcs",
            "**/_darcs/**",
            "**/.darcsrepo",
            "**/.darcsrepo/**",
            "**/-darcs-backup*",
            "**/.darcs-temp-mail"));

    private static final String REGEX_PREFIX = "%regex[";

    private static final String ANT_PREFIX = "%ant[";

    private static final String SUFFIX = "]";

    private final List<AntPattern> includes;

    private final List<AntPattern> excludes;

    private final List<String> files = new ArrayList<>();

    private final List<String> directories = new ArrayList<>();

    /**
     * @param includes the include patterns, or null for {@code **}; null elements are ignored
     * @param excludes the exclude patterns, or null for none; null elements are ignored
     */
    AntPatternScanner(Collection<String> includes, Collection<String> excludes) {
        this.includes = compile(includes == null ? Collections.singletonList("**") : includes);
        this.excludes = compile(excludes == null ? Collections.emptyList() : excludes);
    }

    /**
     * Splits a comma-separated pattern list, dropping empty entries.
     *
     * @param patterns the patterns separated by commas, or null
     * @return the patterns, or null if {@code patterns} is null
     */
    static List<String> split(String patterns) {
        if (patterns == null) {
            return null;
        }
        List<String> list = new ArrayList<>();
        StringTokenizer tokenizer = new StringTokenizer(patterns, ",");
        while (tokenizer.hasMoreTokens()) {
            list.add(tokenizer.nextToken());
        }
        return list;
    }

    /**
     * Scans the base directory. Call once per instance.
     *
     * @param basedir an existing directory
     * @return this scanner, to read the results from
     * @throws IllegalStateException if {@code basedir} does not exist or is not a directory
     */
    AntPatternScanner scan(Path basedir) {
        File dir = basedir.toFile();
        if (!dir.exists()) {
            throw new IllegalStateException("basedir " + dir + " does not exist");
        }
        if (!dir.isDirectory()) {
            throw new IllegalStateException("basedir " + dir + " is not a directory");
        }
        String[] none = new String[0];
        if (isIncluded("", none) && !isExcluded("", none)) {
            directories.add("");
        }
        scan(dir, "", none);
        return this;
    }

    /**
     * @return the included files, relative to the base directory
     */
    List<String> getIncludedFiles() {
        return files;
    }

    /**
     * @return the included directories, relative to the base directory, the base directory itself as {@code ""}
     */
    List<String> getIncludedDirectories() {
        return directories;
    }

    /**
     * Lists with {@link File#list()} and tests with {@link File#isDirectory()} and {@link File#isFile()}, as
     * plexus-utils does: an unreadable directory lists nothing, and a Windows reparse point counts as a file.
     */
    /**
     * @param dirSegments the segments of {@code prefix}, so that each name is split once for all patterns
     */
    private void scan(File dir, String prefix, String[] dirSegments) {
        String[] entries = dir.list();
        if (entries == null) {
            entries = new String[0];
        }
        for (String entryName : entries) {
            String name = prefix + entryName;
            String[] segments = Arrays.copyOf(dirSegments, dirSegments.length + 1);
            segments[dirSegments.length] = entryName;
            File entry = new File(dir, entryName);
            if (entry.isDirectory()) {
                boolean included = isIncluded(name, segments);
                boolean excluded = included && isExcluded(name, segments);
                if (included && !excluded) {
                    directories.add(name);
                    scan(entry, name + File.separator, segments);
                } else if (couldHoldIncluded(name)) {
                    scan(entry, name + File.separator, segments);
                }
            } else if (entry.isFile() && isIncluded(name, segments) && !isExcluded(name, segments)) {
                files.add(name);
            }
        }
    }

    private boolean isIncluded(String name, String[] segments) {
        return matchesAny(includes, name, segments);
    }

    private boolean isExcluded(String name, String[] segments) {
        return matchesAny(excludes, name, segments);
    }

    private static boolean matchesAny(List<AntPattern> patterns, String name, String[] segments) {
        for (AntPattern pattern : patterns) {
            if (pattern.matches(name, segments)) {
                return true;
            }
        }
        return false;
    }

    private boolean couldHoldIncluded(String name) {
        for (AntPattern pattern : includes) {
            if (pattern.couldMatchBelow(name)) {
                return true;
            }
        }
        return false;
    }

    private static List<AntPattern> compile(Collection<String> patterns) {
        List<AntPattern> compiled = new ArrayList<>(patterns.size());
        for (String pattern : patterns) {
            if (pattern != null) {
                compiled.add(new AntPattern(pattern));
            }
        }
        return compiled;
    }

    private static String[] segments(String path, String separator) {
        StringTokenizer tokenizer = new StringTokenizer(path, separator);
        String[] segments = new String[tokenizer.countTokens()];
        for (int i = 0; i < segments.length; i++) {
            segments[i] = tokenizer.nextToken();
        }
        return segments;
    }

    private static boolean isWrapped(String pattern, String prefix) {
        return pattern.length() > prefix.length() + SUFFIX.length()
                && pattern.startsWith(prefix)
                && pattern.endsWith(SUFFIX);
    }

    private static String unwrap(String pattern, String prefix) {
        return pattern.substring(prefix.length(), pattern.length() - SUFFIX.length());
    }

    /**
     * One include or exclude pattern.
     */
    private static final class AntPattern {
        /** The regular expression of a {@code %regex[...]} pattern, else null. */
        private final String regexSource;

        /** {@link #regexSource} compiled on first use, as plexus-utils does: a bad expression fails only there. */
        private Pattern regex;

        /** The Ant pattern after normalization, without a {@code %ant[...]} wrapper. */
        private final String source;

        private final String[] segments;

        /** Where the pattern's trailing run of {@code **} segments starts, which matches any rest of a path. */
        private final int trailingDoubleStars;

        /** How many {@code **} segments come before {@link #trailingDoubleStars}: only two or more backtrack. */
        private final int doubleStars;

        AntPattern(String pattern) {
            String normalized = normalize(pattern.trim());
            regexSource = isWrapped(normalized, REGEX_PREFIX) ? unwrap(normalized, REGEX_PREFIX) : null;
            source = isWrapped(normalized, ANT_PREFIX) ? unwrap(normalized, ANT_PREFIX) : normalized;
            segments = segments(source, File.separator);
            int tail = segments.length;
            while (tail > 0 && "**".equals(segments[tail - 1])) {
                tail--;
            }
            trailingDoubleStars = tail;
            doubleStars =
                    (int) Arrays.stream(segments, 0, tail).filter("**"::equals).count();
        }

        private static String normalize(String pattern) {
            if (pattern.startsWith(REGEX_PREFIX)) {
                return File.separatorChar == '\\' ? pattern.replace("/", "\\\\") : pattern.replace("\\\\", "/");
            }
            String normalized = pattern.replace(File.separatorChar == '/' ? '\\' : '/', File.separatorChar);
            return normalized.endsWith(File.separator) ? normalized + "**" : normalized;
        }

        boolean matches(String name, String[] nameSegments) {
            if (regexSource != null) {
                if (regex == null) {
                    regex = Pattern.compile(regexSource);
                }
                return regex.matcher(name).matches();
            }
            Boolean[][] known = doubleStars > 1 ? new Boolean[segments.length + 1][nameSegments.length + 1] : null;
            return matches(0, nameSegments, 0, known);
        }

        /**
         * @param known the results already computed, so that each pair of positions is matched once; null for a
         *     pattern with at most one {@code **}, which cannot backtrack more than once per position
         */
        private boolean matches(int patternIndex, String[] nameSegments, int nameIndex, Boolean[][] known) {
            if (known != null && known[patternIndex][nameIndex] != null) {
                return known[patternIndex][nameIndex];
            }
            boolean matched;
            if (patternIndex == segments.length) {
                matched = nameIndex == nameSegments.length;
            } else if (patternIndex >= trailingDoubleStars) {
                matched = true;
            } else if ("**".equals(segments[patternIndex])) {
                matched = false;
                for (int next = nameIndex; next <= nameSegments.length && !matched; next++) {
                    matched = matches(patternIndex + 1, nameSegments, next, known);
                }
            } else {
                matched = nameIndex < nameSegments.length
                        && matchesSegment(segments[patternIndex], nameSegments[nameIndex])
                        && matches(patternIndex + 1, nameSegments, nameIndex + 1, known);
            }
            if (known != null) {
                known[patternIndex][nameIndex] = matched;
            }
            return matched;
        }

        /**
         * Whether a path below this directory could match: always for a regular expression, else when the
         * directory matches the pattern's segments up to its first {@code **}. A pattern that starts with the
         * platform separator never reaches below a directory; like plexus-utils, the check is repeated with
         * {@code \} read as {@code /}.
         */
        boolean couldMatchBelow(String dir) {
            if (regexSource != null) {
                return true;
            }
            String slashed = dir.replace('\\', '/');
            return (!source.startsWith(File.separator) && matchesStart(segments(dir, File.separator)))
                    || (slashed.startsWith("/") == source.startsWith("/") && matchesStart(segments(slashed, "/")));
        }

        private boolean matchesStart(String[] dirSegments) {
            int patternIndex = 0;
            int dirIndex = 0;
            while (patternIndex < segments.length && dirIndex < dirSegments.length) {
                if ("**".equals(segments[patternIndex])) {
                    break;
                }
                if (!matchesSegment(segments[patternIndex], dirSegments[dirIndex])) {
                    return false;
                }
                patternIndex++;
                dirIndex++;
            }
            return dirIndex == dirSegments.length || patternIndex < segments.length;
        }

        /**
         * Matches one segment character by character: {@code *} matches any characters, {@code ?} any one.
         */
        private static boolean matchesSegment(String pattern, String name) {
            int p = 0;
            int n = 0;
            int star = -1;
            int starName = 0;
            while (n < name.length()) {
                if (p < pattern.length() && pattern.charAt(p) == '*') {
                    star = p++;
                    starName = n;
                } else if (p < pattern.length() && (pattern.charAt(p) == '?' || pattern.charAt(p) == name.charAt(n))) {
                    p++;
                    n++;
                } else if (star >= 0) {
                    p = star + 1;
                    n = ++starName;
                } else {
                    return false;
                }
            }
            while (p < pattern.length() && pattern.charAt(p) == '*') {
                p++;
            }
            return p == pattern.length();
        }
    }
}
