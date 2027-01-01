/*
 * Copyright 2026-2027 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package rife.bld.extension.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import rife.bld.testing.LoggingExtension;
import rife.bld.testing.TestLogHandler;

import java.io.File;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@SuppressWarnings("PMD.AvoidDuplicateLiterals")
class CollectionToolsTest {

    private static final TestLogHandler testLogHandler = new TestLogHandler();

    @RegisterExtension
    @SuppressWarnings({"LoggerInitializedWithForeignClass", "unused"})
    private static final LoggingExtension loggingExtension = new LoggingExtension(
            Logger.getLogger(CollectionTools.class.getName()),
            testLogHandler
    );

    @Nested
    @DisplayName("combine()")
    class Combine {

        @Test
        @DisplayName("returns empty list when all collections are null")
        void allNullCollectionsReturnsEmpty() {
            var result = CollectionTools.combine((Collection<String>) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when all collections are empty")
        void emptyCollectionsReturnEmpty() {
            var result = CollectionTools.combine(List.of(), List.of());
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("merges multiple collections in order")
        void multipleCollections() {
            var result = CollectionTools.combine(List.of("a", "b"), List.of("c", "d"));
            assertEquals(List.of("a", "b", "c", "d"), result);
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combine((Collection<String>[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        void nullCollectionSkipped() {
            var result = CollectionTools.combine(List.of("a"), null, List.of("b"));
            assertEquals(List.of("a", "b"), result);
        }

        @Test
        @DisplayName("skips null elements within a collection")
        void nullElementsSkipped() {
            var withNulls = new ArrayList<String>();
            withNulls.add("a");
            withNulls.add(null);
            withNulls.add("b");
            var result = CollectionTools.combine(withNulls);
            assertEquals(List.of("a", "b"), result);
        }

        @Test
        @DisplayName("returns unmodifiable list")
        void returnsUnmodifiableList() {
            var result = CollectionTools.combine(List.of("a"));
            assertThrows(UnsupportedOperationException.class, () -> result.add("b"));
        }

        @Test
        @DisplayName("works with Set as input")
        void setInput() {
            var result = CollectionTools.combine(Set.of("x"));
            assertEquals(1, result.size());
            assertTrue(result.contains("x"));
        }

        @Test
        @DisplayName("returns all elements from a single collection")
        void singleCollection() {
            var result = CollectionTools.combine(List.of("a", "b", "c"));
            assertEquals(List.of("a", "b", "c"), result);
        }
    }

    @Nested
    @DisplayName("combineAndMap()")
    class CombineAndMap {

        @Test
        @DisplayName("applies mapper function to each element")
        @SuppressWarnings("unchecked")
        void mapperApplied() {
            var collections = new Collection[]{List.of("a", "bb", "ccc")};
            var result = CollectionTools.combineAndMap(collections, String::length);
            assertEquals(List.of(1, 2, 3), result);
        }

        @Test
        @DisplayName("returns empty list when array is null")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineAndMap(null, String::length);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        @SuppressWarnings("unchecked")
        void nullCollectionSkipped() {
            var collections = new Collection[]{List.of("a"), null, List.of("b")};
            var result = CollectionTools.<String, String>combineAndMap(collections, String::toUpperCase);
            assertEquals(List.of("A", "B"), result);
        }

        @Test
        @DisplayName("skips null elements within collections")
        @SuppressWarnings("unchecked")
        void nullElementsSkipped() {
            var list = new ArrayList<String>();
            list.add("a");
            list.add(null);
            list.add("b");
            var collections = new Collection[]{list};
            var result = CollectionTools.<String, String>combineAndMap(collections, String::toUpperCase);
            assertEquals(List.of("A", "B"), result);
        }
    }

    @Nested
    @DisplayName("combineAndMapVarargs()")
    class CombineAndMapVarargs {

        @Test
        @DisplayName("returns empty list when array is empty")
        void emptyArrayReturnsEmpty() {
            var elements = new String[]{};
            var result = CollectionTools.combineAndMapVarargs(elements, String::toUpperCase);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("applies mapper function to each element")
        void mapperApplied() {
            var elements = new String[]{"a", "bb", "ccc"};
            var result = CollectionTools.combineAndMapVarargs(elements, String::length);
            assertEquals(List.of(1, 2, 3), result);
        }

        @Test
        @DisplayName("returns empty list when array is null")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineAndMapVarargs(null, String::length);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var elements = new String[]{"a", null, "b"};
            var result = CollectionTools.combineAndMapVarargs(elements, String::toUpperCase);
            assertEquals(List.of("A", "B"), result);
        }
    }

    @Nested
    @DisplayName("combineFilesToPaths()")
    class CombineFilesToPaths {

        @Test
        @DisplayName("returns empty list for empty collections")
        void emptyCollectionsReturnEmpty() {
            var result = CollectionTools.combineFilesToPaths(List.of());
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns Path objects for each file")
        void filesToPaths() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combineFilesToPaths(List.of(file1, file2));
            assertEquals(List.of(file1.toPath(), file2.toPath()), result);
        }

        @Test
        @DisplayName("merges multiple File collections in order")
        void multipleCollections() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var file3 = new File("tmp/c.txt");
            var result = CollectionTools.combineFilesToPaths(
                    List.of(file1, file2), List.of(file3));
            assertEquals(List.of(file1.toPath(), file2.toPath(), file3.toPath()), result);
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineFilesToPaths((Collection<File>[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        void nullCollectionSkipped() {
            var file = new File("tmp/a.txt");
            var result = CollectionTools.combineFilesToPaths(List.of(file), null);
            assertEquals(List.of(file.toPath()), result);
        }

        @Test
        @DisplayName("skips null elements within a collection")
        void nullElementsSkipped() {
            var list = new ArrayList<File>();
            list.add(new File("tmp/a.txt"));
            list.add(null);
            list.add(new File("/tmp/b.txt"));
            var result = CollectionTools.combineFilesToPaths(list);
            assertEquals(2, result.size());
        }

        @Test
        @DisplayName("round-trips with combinePathsToFiles")
        void roundTrip() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var files = List.of(file1, file2);
            var paths = CollectionTools.combineFilesToPaths(files);
            var result = CollectionTools.combinePathsToFiles(paths);
            assertEquals(files, result);
        }
    }

    @Nested
    @DisplayName("combineFilesToPaths() varargs")
    class CombineFilesToPathsVarargs {

        @Test
        @DisplayName("returns empty list when all elements are null")
        void allNullElementsReturnEmpty() {
            var result = CollectionTools.combineFilesToPaths((File) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns Path objects for each file")
        void filesToPaths() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combineFilesToPaths(file1, file2);
            assertEquals(List.of(file1.toPath(), file2.toPath()), result);
        }

        @Test
        @DisplayName("returns empty list when called with no arguments")
        void noArgumentsReturnEmpty() {
            var result = CollectionTools.combineFilesToPaths(new File[0]);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineFilesToPaths((File[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combineFilesToPaths(file1, null, file2);
            assertEquals(List.of(file1.toPath(), file2.toPath()), result);
        }

        @Test
        @DisplayName("round-trips with combinePathsToFiles varargs")
        void roundTrip() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var paths = CollectionTools.combineFilesToPaths(file1, file2);
            var result = CollectionTools.combinePathsToFiles(paths.toArray(new Path[0]));
            assertEquals(List.of(file1, file2), result);
        }

        @Test
        @DisplayName("works with a single file")
        void singleFile() {
            var file = new File("tmp/a.txt");
            var result = CollectionTools.combineFilesToPaths(file);
            assertEquals(List.of(file.toPath()), result);
        }
    }

    @Nested
    @DisplayName("combineFilesToStrings()")
    class CombineFilesToStrings {

        @Test
        @DisplayName("keeps an already-absolute path unchanged")
        void absolutePathUnchanged() {
            var file = new File("/tmp/a.txt").getAbsoluteFile();
            var result = CollectionTools.combineFilesToStrings(List.of(file));
            assertEquals(file.getAbsolutePath(), result.get(0));
        }

        @Test
        @DisplayName("returns absolute paths for all files")
        void absolutePaths() {
            var file1 = new File("foo/bar.txt");
            var file2 = new File("baz/qux.txt");
            var result = CollectionTools.combineFilesToStrings(List.of(file1, file2));
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("returns empty list for empty collections")
        void emptyCollectionsReturnEmpty() {
            var result = CollectionTools.combineFilesToStrings(List.of());
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("merges multiple File collections in order")
        void multipleCollections() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var file3 = new File("tmp/c.txt");
            var result = CollectionTools.combineFilesToStrings(
                    List.of(file1, file2), List.of(file3));
            assertEquals(List.of(
                    file1.getAbsolutePath(),
                    file2.getAbsolutePath(),
                    file3.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineFilesToStrings((Collection<File>[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        void nullCollectionSkipped() {
            var file = new File("tmp/a.txt");
            var result = CollectionTools.combineFilesToStrings(List.of(file), null);
            assertEquals(List.of(file.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("skips null elements within a collection")
        void nullElementsSkipped() {
            var list = new ArrayList<File>();
            list.add(new File("tmp/a.txt"));
            list.add(null);
            list.add(new File("/tmp/b.txt"));
            var result = CollectionTools.combineFilesToStrings(list);
            assertEquals(2, result.size());
        }

        @Test
        @DisplayName("collapses redundant parent segments during normalization")
        void redundantSegmentsNormalized() {
            var file = new File("foo/./bar/../baz.txt");
            var result = CollectionTools.combineFilesToStrings(List.of(file));
            assertFalse(result.get(0).contains("./"));
            assertFalse(result.get(0).contains(".."));
            assertEquals(new File("foo/baz.txt").getAbsolutePath(), result.get(0));
        }

        @Test
        @DisplayName("resolves relative paths to absolute using working directory")
        void relativePathBecomesAbsolute() {
            var file = new File("relative/path.txt");
            var result = CollectionTools.combineFilesToStrings(List.of(file));
            assertTrue(new File(result.get(0)).isAbsolute());
        }
    }

    @Nested
    @DisplayName("combineFilesToStrings() varargs")
    class CombineFilesToStringsVarargs {

        @Test
        @DisplayName("returns absolute paths for all files")
        void absolutePaths() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combineFilesToStrings(file1, file2);
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("returns empty list when all elements are null")
        void allNullElementsReturnEmpty() {
            var result = CollectionTools.combineFilesToStrings((File) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with no arguments")
        void noArgumentsReturnEmpty() {
            var result = CollectionTools.combineFilesToStrings(new File[0]);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineFilesToStrings((File[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combineFilesToStrings(file1, null, file2);
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("resolves relative paths to absolute using working directory")
        void relativePathBecomesAbsolute() {
            var file = new File("relative/path.txt");
            var result = CollectionTools.combineFilesToStrings(file);
            assertTrue(new File(result.get(0)).isAbsolute());
        }

        @Test
        @DisplayName("works with a single file")
        void singleFile() {
            var file = new File("tmp/a.txt");
            var result = CollectionTools.combineFilesToStrings(file);
            assertEquals(List.of(file.getAbsolutePath()), result);
        }
    }

    @Nested
    @DisplayName("combinePathsToFiles()")
    class CombinePathsToFiles {

        @Test
        @DisplayName("returns empty list for empty collections")
        void emptyCollectionsReturnEmpty() {
            var result = CollectionTools.combinePathsToFiles(List.of());
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("merges multiple Path collections in order")
        void multipleCollections() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var file3 = new File("tmp/c.txt");
            var result = CollectionTools.combinePathsToFiles(
                    List.of(file1.toPath()), List.of(file2.toPath(), file3.toPath()));
            assertEquals(List.of(file1, file2, file3), result);
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combinePathsToFiles((Collection<Path>[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        void nullCollectionSkipped() {
            var file1 = new File("tmp/a.txt");
            var result = CollectionTools.combinePathsToFiles(
                    List.of(file1.toPath()), null);
            assertEquals(List.of(file1), result);
        }

        @Test
        @DisplayName("skips null elements within a collection")
        void nullElementsSkipped() {
            var list = new ArrayList<Path>();
            list.add(Path.of("tmp/a.txt"));
            list.add(null);
            list.add(Path.of("/tmp/b.txt"));
            var result = CollectionTools.combinePathsToFiles(list);
            assertEquals(2, result.size());
        }

        @Test
        @DisplayName("returns File objects for each path")
        void pathsToFiles() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combinePathsToFiles(List.of(file1.toPath(), file2.toPath()));
            assertEquals(List.of(file1, file2), result);
        }

        @Test
        @DisplayName("round-trips with combineFilesToStrings")
        void roundTrip() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var paths = List.of(file1.toPath(), file2.toPath());
            var files = CollectionTools.combinePathsToFiles(paths);
            var strings = CollectionTools.combineFilesToStrings(files);
            assertEquals(
                    paths.stream().map(p -> p.toFile().getAbsolutePath()).toList(),
                    strings);
        }
    }

    @Nested
    @DisplayName("combinePathsToFiles() varargs")
    class CombinePathsToFilesVarargs {

        @Test
        @DisplayName("returns empty list when all elements are null")
        void allNullElementsReturnEmpty() {
            var result = CollectionTools.combinePathsToFiles((Path) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with no arguments")
        void noArgumentsReturnEmpty() {
            var result = CollectionTools.combinePathsToFiles(new Path[0]);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combinePathsToFiles((Path[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combinePathsToFiles(file1.toPath(), null, file2.toPath());
            assertEquals(List.of(file1, file2), result);
        }

        @Test
        @DisplayName("returns File objects for each path")
        void pathsToFiles() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combinePathsToFiles(file1.toPath(), file2.toPath());
            assertEquals(List.of(file1, file2), result);
        }

        @Test
        @DisplayName("round-trips with combineFilesToStrings varargs")
        void roundTrip() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var files = CollectionTools.combinePathsToFiles(file1.toPath(), file2.toPath());
            var strings = CollectionTools.combineFilesToStrings(files.toArray(new File[0]));
            assertEquals(
                    List.of(file1.getAbsolutePath(), file2.getAbsolutePath()),
                    strings);
        }

        @Test
        @DisplayName("works with a single path")
        void singlePath() {
            var path = Path.of("tmp/a.txt");
            var result = CollectionTools.combinePathsToFiles(path);
            assertEquals(List.of(new File("tmp/a.txt")), result);
        }
    }

    @Nested
    @DisplayName("combinePathsToStrings()")
    class CombinePathsToStrings {

        @Test
        @DisplayName("returns empty list for empty collections")
        void emptyCollectionsReturnEmpty() {
            var result = CollectionTools.combinePathsToStrings(List.of());
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("merges multiple Path collections in order")
        void multipleCollections() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var file3 = new File("tmp/c.txt");
            var result = CollectionTools.combinePathsToStrings(
                    List.of(file1.toPath()), List.of(file2.toPath(), file3.toPath()));
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath(), file3.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combinePathsToStrings((Collection<Path>[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        void nullCollectionSkipped() {
            var file1 = new File("tmp/a.txt");
            var result = CollectionTools.combinePathsToStrings(file1.toPath(), null);
            assertEquals(List.of(file1.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("skips null elements within a collection")
        void nullElementsSkipped() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var list = new ArrayList<Path>();
            list.add(file1.toPath());
            list.add(null);
            list.add(file2.toPath());
            var result = CollectionTools.combinePathsToStrings(list);
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("returns string representation of each path")
        void pathToString() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combinePathsToStrings(List.of(file1.toPath(), file2.toPath()));
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }
    }

    @Nested
    @DisplayName("combinePathsToStrings() varargs")
    class CombinePathsToStringsVarargs {

        @Test
        @DisplayName("returns empty list when all elements are null")
        void allNullElementsReturnEmpty() {
            var result = CollectionTools.combinePathsToStrings((Path) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with no arguments")
        void noArgumentsReturnEmpty() {
            var result = CollectionTools.combinePathsToStrings(new Path[0]);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combinePathsToStrings((Path[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combinePathsToStrings(file1.toPath(), null, file2.toPath());
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("returns string representation of each path")
        void pathToString() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combinePathsToStrings(file1.toPath(), file2.toPath());
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("works with a single path")
        void singlePath() {
            var path = Path.of("tmp/a.txt");
            var result = CollectionTools.combinePathsToStrings(path);
            assertEquals(List.of(path.toAbsolutePath().toString()), result);
        }
    }

    @Nested
    @DisplayName("combineStringsToFiles()")
    class CombineStringsToFiles {

        @Test
        @DisplayName("returns empty list for empty collections")
        void emptyCollectionsReturnEmpty() {
            var result = CollectionTools.combineStringsToFiles(List.of());
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("merges multiple string collections in order")
        void multipleCollections() {
            var result = CollectionTools.combineStringsToFiles(
                    List.of("tmp/a.txt"), List.of("/tmp/b.txt", "tmp/c.txt"));
            assertEquals(List.of(
                    new File("tmp/a.txt"),
                    new File("/tmp/b.txt"),
                    new File("tmp/c.txt")), result);
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineStringsToFiles((Collection<String>[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        void nullCollectionSkipped() {
            var result = CollectionTools.combineStringsToFiles(
                    List.of("tmp/a.txt"), null);
            assertEquals(List.of(new File("tmp/a.txt")), result);
        }

        @Test
        @DisplayName("skips null elements within a collection")
        void nullElementsSkipped() {
            var list = new ArrayList<String>();
            list.add("tmp/a.txt");
            list.add(null);
            list.add("/tmp/b.txt");
            var result = CollectionTools.combineStringsToFiles(list);
            assertEquals(2, result.size());
        }

        @Test
        @DisplayName("round-trips with combineFilesToStrings")
        void roundTrip() {
            var paths = List.of("tmp/a.txt", "/tmp/b.txt");
            var files = CollectionTools.combineStringsToFiles(paths);
            var strings = CollectionTools.combineFilesToStrings(files);
            assertEquals(
                    paths.stream().map(s -> new File(s).getAbsolutePath()).toList(),
                    strings);
        }

        @Test
        @DisplayName("returns File objects for each string")
        void stringsToFiles() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var result = CollectionTools.combineStringsToFiles(List.of(file1.getPath(), file2.getPath()));
            assertEquals(List.of(file1, file2), result);
        }
    }

    @Nested
    @DisplayName("combineStringsToFiles() varargs")
    class CombineStringsToFilesVarargs {

        @Test
        @DisplayName("returns empty list when all elements are null")
        void allNullElementsReturnEmpty() {
            var result = CollectionTools.combineStringsToFiles((String) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with no arguments")
        void noArgumentsReturnEmpty() {
            var result = CollectionTools.combineStringsToFiles(new String[0]);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineStringsToFiles((String[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var file1 = new File("tmp/a.txt").getAbsolutePath();
            var file2 = new File("/tmp/b.txt").getAbsolutePath();
            var result = CollectionTools.combineStringsToFiles(file1, null, file2);
            assertEquals(List.of(new File(file1), new File(file2)), result);
        }

        @Test
        @DisplayName("round-trips with combineFilesToStrings varargs")
        void roundTrip() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var files = CollectionTools.combineStringsToFiles(
                    file1.getAbsolutePath(), file2.getAbsolutePath());
            var strings = CollectionTools.combineFilesToStrings(files.toArray(new File[0]));
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), strings);
        }

        @Test
        @DisplayName("works with a single string")
        void singleString() {
            var result = CollectionTools.combineStringsToFiles("tmp/a.txt");
            assertEquals(List.of(new File("tmp/a.txt")), result);
        }

        @Test
        @DisplayName("returns File objects for each string")
        void stringsToFiles() {
            var file1 = new File("tmp/a.txt").getAbsolutePath();
            var file2 = new File("/tmp/b.txt").getAbsolutePath();
            var result = CollectionTools.combineStringsToFiles(file1, file2);
            assertEquals(List.of(new File(file1), new File(file2)), result);
        }
    }

    @Nested
    @DisplayName("combineStringsToPaths()")
    class CombineStringsToPaths {

        @Test
        @DisplayName("returns empty list when all collections are null")
        void allNullCollectionsReturnEmpty() {
            var result = CollectionTools.combineStringsToPaths(
                    (Collection<String>) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list for empty collections")
        void emptyCollectionsReturnEmpty() {
            var result = CollectionTools.combineStringsToPaths(List.of());
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("propagates InvalidPathException for malformed path strings")
        void malformedStringThrows() {
            assertThrows(InvalidPathException.class,
                    () -> CollectionTools.combineStringsToPaths("\u0000bad"));
        }

        @Test
        @DisplayName("merges multiple string collections in order")
        void multipleCollections() {
            var result = CollectionTools.combineStringsToPaths(
                    List.of("tmp/a.txt"), List.of("/tmp/b.txt", "tmp/c.txt"));
            assertEquals(List.of(
                    Path.of("tmp/a.txt"),
                    Path.of("/tmp/b.txt"),
                    Path.of("tmp/c.txt")), result);
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineStringsToPaths((Collection<String>[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null collections")
        void nullCollectionSkipped() {
            var result = CollectionTools.combineStringsToPaths(
                    List.of("tmp/a.txt"), null);
            assertEquals(List.of(Path.of("tmp/a.txt")), result);
        }

        @Test
        @DisplayName("skips null elements within a collection")
        void nullElementsSkipped() {
            var list = new ArrayList<String>();
            list.add("tmp/a.txt");
            list.add(null);
            list.add("/tmp/b.txt");
            var result = CollectionTools.combineStringsToPaths(list);
            assertEquals(2, result.size());
        }

        @Test
        @DisplayName("preserves relative path strings without resolving them")
        void relativePathPreserved() {
            var result = CollectionTools.combineStringsToPaths(
                    List.of("relative/path.txt"));
            assertEquals(Path.of("relative/path.txt"), result.get(0));
        }

        @Test
        @DisplayName("round-trips with combinePathsToStrings")
        void roundTrip() {
            var strings = List.of("tmp/a.txt", "/tmp/b.txt");
            var paths = CollectionTools.combineStringsToPaths(strings);
            var result = CollectionTools.combinePathsToStrings(paths);
            assertEquals(
                    List.of(
                            Path.of(strings.get(0)).toAbsolutePath().toString(),
                            Path.of(strings.get(1)).toAbsolutePath().toString()
                    )
                    , result);
        }

        @Test
        @DisplayName("returns Path objects for each string")
        void stringsToPaths() {
            var result = CollectionTools.combineStringsToPaths(
                    List.of("tmp/a.txt", "/tmp/b.txt"));
            assertEquals(List.of(Path.of("tmp/a.txt"), Path.of("/tmp/b.txt")), result);
        }
    }

    @Nested
    @DisplayName("combineStringsToPaths() varargs")
    class CombineStringsToPathsVarargs {

        @Test
        @DisplayName("returns empty list when all elements are null")
        void allNullElementsReturnEmpty() {
            var result = CollectionTools.combineStringsToPaths((String) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with no arguments")
        void noArgumentsReturnEmpty() {
            var result = CollectionTools.combineStringsToPaths(new String[0]);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combineStringsToPaths((String[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var result = CollectionTools.combineStringsToPaths("tmp/a.txt", null, "/tmp/b.txt");
            assertEquals(List.of(Path.of("tmp/a.txt"), Path.of("/tmp/b.txt")), result);
        }

        @Test
        @DisplayName("preserves relative path strings without resolving them")
        void relativePathPreserved() {
            var result = CollectionTools.combineStringsToPaths("relative/path.txt");
            assertEquals(Path.of("relative/path.txt"), result.get(0));
        }

        @Test
        @DisplayName("round-trips with combinePathsToStrings varargs")
        void roundTrip() {
            var file1 = new File("tmp/a.txt");
            var file2 = new File("/tmp/b.txt");
            var paths = CollectionTools.combineStringsToPaths("tmp/a.txt", "/tmp/b.txt");
            var result = CollectionTools.combinePathsToStrings(paths.toArray(new Path[0]));
            assertEquals(List.of(file1.getAbsolutePath(), file2.getAbsolutePath()), result);
        }

        @Test
        @DisplayName("works with a single string")
        void singleString() {
            var result = CollectionTools.combineStringsToPaths("tmp/a.txt");
            assertEquals(List.of(Path.of("tmp/a.txt")), result);
        }

        @Test
        @DisplayName("returns Path objects for each string")
        void stringsToPaths() {
            var result = CollectionTools.combineStringsToPaths("tmp/a.txt", "/tmp/b.txt");
            assertEquals(List.of(Path.of("tmp/a.txt"), Path.of("/tmp/b.txt")), result);
        }
    }

    @Nested
    @DisplayName("combine() varargs")
    class CombineVarargs {

        @Test
        @DisplayName("returns empty list when all elements are null")
        void allNullElementsReturnEmpty() {
            var result = CollectionTools.combine((String) null, null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with no arguments")
        void noArgumentsReturnEmpty() {
            var result = CollectionTools.combine(new String[0]);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("returns empty list when called with null array")
        void nullArrayReturnsEmpty() {
            var result = CollectionTools.combine((String[]) null);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("skips null elements")
        void nullElementsSkipped() {
            var result = CollectionTools.combine("a", null, "b");
            assertEquals(List.of("a", "b"), result);
        }

        @Test
        @DisplayName("returns unmodifiable list")
        void returnsUnmodifiableList() {
            var result = CollectionTools.combine("a");
            assertThrows(UnsupportedOperationException.class, () -> result.add("b"));
        }

        @Test
        @DisplayName("works with a single element")
        void singleElement() {
            var result = CollectionTools.combine("only");
            assertEquals(List.of("only"), result);
        }

        @Test
        @DisplayName("returns all elements from a single vararg call")
        void singleVararg() {
            var result = CollectionTools.combine("a", "b", "c");
            assertEquals(List.of("a", "b", "c"), result);
        }
    }

    @Nested
    @DisplayName("logging behavior")
    class LoggingBehaviorTest {

        @BeforeEach
        void clearLog() {
            testLogHandler.clear();
        }

        @Test
        @DisplayName("reports combined categories in stable order")
        @SuppressWarnings("unchecked")
        void combinedCategoriesInStableOrder() {
            var collections = new Collection[]{
                    null,
                    Collections.emptyList(),
                    Arrays.asList(null, "x")
            };
            CollectionTools.<String, String>combineAndMap(
                    collections, s -> s.equals("x") ? null : s);
            assertTrue(testLogHandler.containsExactMessage(
                    "Dropped null collections, null elements, null mapper results, empty collections"));
        }

        @Test
        @DisplayName("logs when empty collections are dropped")
        void logsEmptyCollections() {
            var result = CollectionTools.combineFilesToPaths(
                    Collections.emptyList(),
                    List.of(new File("a"))
            );
            assertEquals(1, result.size());
            testLogHandler.printLogMessages();
            assertTrue(testLogHandler.containsExactMessage("Dropped empty collections"));
        }

        @Test
        @DisplayName("does not log when nothing is dropped")
        void logsNothingWhenNothingDropped() {
            var result = CollectionTools.combine("a", "b");
            assertEquals(2, result.size());
            assertTrue(testLogHandler.isEmpty());
        }

        @Test
        @DisplayName("logs when both null and empty collections are dropped")
        void logsNullAndEmptyCollections() {
            var result = CollectionTools.combineFilesToPaths(
                    null,
                    Collections.emptyList(),
                    List.of(new File("a"))
            );
            assertEquals(1, result.size());
            testLogHandler.printLogMessages();
            assertTrue(testLogHandler.containsExactMessage("Dropped null collections, empty collections"));
        }

        @Test
        @DisplayName("logs when null collections are dropped")
        void logsNullCollections() {
            var result = CollectionTools.combineFilesToPaths(
                    null,
                    List.of(new File("a"))
            );
            assertEquals(1, result.size());
            testLogHandler.printLogMessages();
            assertTrue(testLogHandler.containsExactMessage("Dropped null collections"));
        }

        @Test
        @DisplayName("logs when collections array is null")
        void logsNullCollectionsArray() {
            var result = CollectionTools.combine((Collection<String>[]) null);
            assertTrue(result.isEmpty());
            assertTrue(testLogHandler.containsExactMessage("Ignored null collections array"));
        }

        @Test
        @DisplayName("logs when null elements are dropped (collections)")
        void logsNullElementsCollections() {
            var result = CollectionTools.combineFilesToPaths(
                    Arrays.asList(null, new File("a"))
            );
            assertEquals(1, result.size());
            testLogHandler.printLogMessages();
            assertTrue(testLogHandler.containsExactMessage("Dropped null elements"));
        }

        @Test
        @DisplayName("logs when null elements are dropped (varargs)")
        void logsNullElementsVarargs() {
            var result = CollectionTools.combineFilesToPaths(
                    null,
                    new File("a"),
                    null
            );
            assertEquals(1, result.size());
            testLogHandler.printLogMessages();
            assertTrue(testLogHandler.containsExactMessage("Dropped null elements"));
        }

        @Test
        @DisplayName("logs when null mapper results are dropped")
        @SuppressWarnings("unchecked")
        void logsNullMappedResults() {
            var collections = new Collection[]{List.of("a", "b")};
            var result = CollectionTools.<String, String>combineAndMap(
                    collections, s -> s.equals("a") ? s.toUpperCase() : null);
            assertEquals(List.of("A"), result);
            assertTrue(testLogHandler.containsExactMessage("Dropped null mapper results"));
        }

        @Test
        @DisplayName("logs when varargs array is null")
        void logsNullVarargsArray() {
            var result = CollectionTools.combine((String[]) null);
            assertTrue(result.isEmpty());
            assertTrue(testLogHandler.containsExactMessage("Ignored null varargs array"));
        }

        @Test
        @DisplayName("does not log when called with empty varargs array")
        void noLoggingOnEmptyVarargs() {
            var result = CollectionTools.combine(new String[0]);
            assertTrue(result.isEmpty());
            assertTrue(testLogHandler.isEmpty());
        }

        @Test
        @DisplayName("does not log when FINE level is disabled")
        void noLoggingWhenFineDisabled() {
            var logger = Logger.getLogger(CollectionTools.class.getName());
            var previous = logger.getLevel();
            logger.setLevel(Level.INFO);
            try {
                var result = CollectionTools.combineFilesToPaths(
                        null, List.of(new File("a")));
                assertEquals(1, result.size());
                assertTrue(testLogHandler.isEmpty());
            } finally {
                logger.setLevel(previous);
            }
        }
    }

    @Nested
    @DisplayName("no-argument overloads")
    class NoArgumentOverloads {

        @Test
        @DisplayName("combineFilesToPaths() returns empty list")
        void combineFilesToPathsNoArgs() {
            assertTrue(CollectionTools.combineFilesToPaths().isEmpty());
        }

        @Test
        @DisplayName("combineFilesToStrings() returns empty list")
        void combineFilesToStringsNoArgs() {
            assertTrue(CollectionTools.combineFilesToStrings().isEmpty());
        }

        @Test
        @DisplayName("combinePathsToFiles() returns empty list")
        void combinePathsToFilesNoArgs() {
            assertTrue(CollectionTools.combinePathsToFiles().isEmpty());
        }

        @Test
        @DisplayName("combinePathsToStrings() returns empty list")
        void combinePathsToStringsNoArgs() {
            assertTrue(CollectionTools.combinePathsToStrings().isEmpty());
        }

        @Test
        @DisplayName("combineStringsToFiles() returns empty list")
        void combineStringsToFilesNoArgs() {
            assertTrue(CollectionTools.combineStringsToFiles().isEmpty());
        }

        @Test
        @DisplayName("combineStringsToPaths() returns empty list")
        void combineStringsToPathsNoArgs() {
            assertTrue(CollectionTools.combineStringsToPaths().isEmpty());
        }
    }
}
