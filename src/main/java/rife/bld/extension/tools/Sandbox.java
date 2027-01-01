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

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import rife.bld.BaseProject;
import rife.bld.BldVersion;
import rife.bld.dependencies.*;
import rife.tools.FileUtils;
import rife.tools.Product;
import rife.tools.exceptions.FileUtilsErrorException;

import java.io.*;
import java.net.URL;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages a per-extension sandbox at {@code lib/.sandbox/<extensionName>} for caching
 * resolved dependencies and downloaded ZIP archives.
 * <p>
 * A download is skipped when a recorded snapshot is still valid: the resolution inputs, the
 * extension name, the JVM version, and the on-disk content of the target directory must all
 * match. Downloads for the same extension are serialized; different extensions may proceed
 * in parallel.
 * <p>
 * <strong>Note:</strong> root-level and subdirectory downloads for the same extension share a
 * single directory tree. The root snapshot's content hash covers its subdirectories and a root
 * download deletes them, so mixing {@code downloadX(...)} with and without a {@code subDirectory}
 * argument causes the two snapshots to invalidate each other and forces re-downloads. Use one
 * mode (root <em>or</em> subdirectory) per extension.
 *
 * @author <a href="https://erik.thauvin.net/">Erik C. Thauvin</a>
 * @since 1.4
 */
@NullMarked
@SuppressWarnings({"PMD.ExcessiveImports", "PMD.CouplingBetweenObjects"})
public final class Sandbox {

    private static final String DEPENDENCIES = "dependencies";
    /**
     * Extension names: alphanumeric at both ends, only {@code [A-Za-z0-9._-]} inside.
     */
    private static final Pattern EXTENSION_NAME_PATTERN =
            Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?");
    private static final String GITIGNORE = ".gitignore";
    /**
     * Upper bound on the central directory size read for Unix permission metadata.
     */
    private static final long MAX_CENTRAL_DIRECTORY_BYTES = 64L * 1024 * 1024;
    /**
     * Upper bound on the total number of bytes extracted from a ZIP; guards against zip bombs.
     */
    private static final long MAX_EXTRACTED_BYTES = 2L * 1024 * 1024 * 1024;
    private static final String REPOSITORIES = "repositories";
    private static final String SANDBOX_DIRECTORY = ".sandbox";
    private static final String SANDBOX_DIR_CREATE_ERROR = "Could not create sandbox directory: ";
    private static final int ZIP64_END_OF_CENTRAL_DIRECTORY_LOCATOR_SIGNATURE = 0x07064b50;
    private static final int ZIP64_END_OF_CENTRAL_DIRECTORY_SIGNATURE = 0x06064b50;
    private static final int ZIP_CENTRAL_DIRECTORY_SIGNATURE = 0x02014b50;
    private static final int ZIP_CONNECT_TIMEOUT_MILLIS = 30_000;
    private static final int ZIP_END_OF_CENTRAL_DIRECTORY_SIGNATURE = 0x06054b50;
    private static final int ZIP_OSX_HOST = 19;
    private static final int ZIP_READ_TIMEOUT_MILLIS = 60_000;
    private static final int ZIP_UNIX_FILE_TYPE_MASK = 0xF000;
    private static final int ZIP_UNIX_HOST = 3;
    private static final int ZIP_UNIX_SYMLINK_TYPE = 0xA000;
    private static final ArtifactRetriever artifactRetriever = ArtifactRetriever.cachingInstance();
    private static final ConcurrentMap<Path, ReentrantLock> directoryLocks = new ConcurrentHashMap<>();
    private static final AtomicReference<Supplier<String>> jvmVersionSupplier =
            new AtomicReference<>(() -> Runtime.version().toString());
    private static final Logger logger = Logger.getLogger(Sandbox.class.getName());
    private static final ReentrantLock snapshotLock = new ReentrantLock();
    private final String extensionName_;
    private final BaseProject project_;
    private final Path sandboxDirectory_;
    private final Path sandboxExtensionDirectory_;
    private final Path sandboxSnapshotFile_;
    private final boolean silent_;

    /**
     * Creates a sandbox for the given extension.
     *
     * @param extensionName the extension name; must start and end with an ASCII alphanumeric
     *                      character and contain only {@code [A-Za-z0-9._-]}
     * @param project       the project used to resolve {@code lib/bld}
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code extensionName} is blank or invalid
     * @see #Sandbox(String, BaseProject, Boolean)
     */
    public Sandbox(String extensionName, BaseProject project) {
        this(extensionName, project, Boolean.FALSE);
    }

    /**
     * Creates a sandbox for the given extension.
     *
     * @param extensionName the extension name; must start and end with an ASCII alphanumeric
     *                      character and contain only {@code [A-Za-z0-9._-]}
     * @param project       the project used to resolve {@code lib/bld}
     * @param silent        Indicates whether the operations should be silent or not.
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code extensionName} is blank or invalid
     */
    public Sandbox(String extensionName, BaseProject project, Boolean silent) {
        Objects.requireNonNull(silent, "silent");
        project_ = ObjectTools.requireNonNull(project, "project");
        silent_ = silent;
        extensionName_ = TextTools.requireNotBlank(extensionName, "extensionName");
        requireValidExtensionName(extensionName_);
        // Sibling of lib/bld, not a child: keeps the sandbox off the wrapper's classpath.
        sandboxDirectory_ = project_.libBldDirectory().toPath()
                .resolveSibling(SANDBOX_DIRECTORY)
                .toAbsolutePath()
                .normalize();
        sandboxExtensionDirectory_ = sandboxDirectory_.resolve(extensionName_).normalize();
        sandboxSnapshotFile_ = sandboxDirectory_.resolve("sandbox.snapshot");
    }

    private static void applyZipPermissions(Path targetDirectory,
                                            Map<String, Set<PosixFilePermission>> permissions) {
        if (permissions.isEmpty()) {
            return;
        }
        for (var entry : permissions.entrySet()) {
            Path target;
            try {
                target = targetDirectory.resolve(entry.getKey()).normalize();
            } catch (InvalidPathException e) {
                continue;
            }
            if (!target.startsWith(targetDirectory)
                    || !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                Files.setPosixFilePermissions(target, entry.getValue());
            } catch (UnsupportedOperationException e) {
                return;
            } catch (IOException e) {
                if (logger.isLoggable(Level.FINE)) {
                    logger.log(Level.FINE, "Could not set ZIP permissions on {0}", target);
                }
            }
        }
    }

    @SuppressFBWarnings("EXS_EXCEPTION_SOFTENING_NO_CONSTRAINTS")
    private static Path createStagingDirectory(Path sandboxDirectory) {
        try {
            return Files.createTempDirectory(sandboxDirectory, ".staging-");
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "Could not create sandbox staging directory: " + sandboxDirectory, e);
        }
    }

    @SuppressFBWarnings("EXS_EXCEPTION_SOFTENING_NO_CONSTRAINTS")
    private static void deleteDirectory(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try {
            FileUtils.deleteDirectory(directory.toFile());
        } catch (FileUtilsErrorException e) {
            throw new IllegalStateException("Could not delete sandbox directory: " + directory, e);
        }
        if (Files.exists(directory)) {
            throw new IllegalStateException("Could not delete sandbox directory: " + directory);
        }
    }

    /**
     * Returns the directory itself and each of its ancestor directories, without trailing
     * slashes, e.g. {@code "lib/.sandbox/"} → {@code ["lib/.sandbox", "lib"]}. A pattern that
     * matches any of these (such as {@code lib/}) ignores the entry.
     */
    private static List<String> directoryCandidates(String entry) {
        var trimmed = entry;
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        var candidates = new ArrayList<String>();
        var current = trimmed;
        while (!current.isEmpty()) {
            candidates.add(current);
            var slash = current.lastIndexOf('/');
            current = (slash < 0) ? "" : current.substring(0, slash);
        }
        return candidates;
    }

    private static void downloadArchive(URLConnection connection, Path tempZip) throws IOException {
        long total = 0L;
        var buffer = new byte[8192];
        try (var in = connection.getInputStream();
             var out = Files.newOutputStream(tempZip)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_EXTRACTED_BYTES) {
                    throw new IOException("ZIP archive exceeds maximum allowed size ("
                            + MAX_EXTRACTED_BYTES + " bytes)");
                }
                out.write(buffer, 0, read);
            }
        }
    }

    /**
     * Creates a {@code .gitignore} file in the sandbox's parent directory (e.g. {@code lib})
     * containing {@code .sandbox/}, so that git ignores the sandbox directory. The file is
     * only created if one does not already exist; an existing file is left untouched.
     *
     * <p>Before creating the file, the sandbox's grandparent directory (the parent of the
     * sandbox's parent) is checked for an existing {@code .gitignore}. If that file already
     * ignores this sandbox—directly, through an ancestor directory, or through a glob such as
     * {@code lib/.sandbox/**}—no {@code .gitignore} is created in the parent directory, as it
     * would be redundant.
     *
     * @param sandboxDirectory the sandbox root directory
     * @param silent           Indicates whether the operations should be silent or not.
     */
    private static void ensureGitIgnore(Path sandboxDirectory, boolean silent) {
        var parent = sandboxDirectory.getParent();
        if (parent == null) {
            if (!silent && logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE,
                        "Skipping git ignore setup: no parent for {0}", sandboxDirectory);
            }
            return;
        }

        // If the grandparent's .gitignore already ignores this sandbox (e.g. "lib/.sandbox/"),
        // don't create a redundant .gitignore in the parent directory.
        var grandParent = parent.getParent();
        if (grandParent != null) {
            var grandParentGitIgnore = grandParent.resolve(GITIGNORE);
            if (Files.exists(grandParentGitIgnore)) {
                var entry = grandParent.relativize(sandboxDirectory).toString().replace('\\', '/') + "/";
                try {
                    if (isIgnoredByGitIgnore(
                            Files.readString(grandParentGitIgnore, StandardCharsets.UTF_8), entry)) {
                        if (!silent && logger.isLoggable(Level.FINE)) {
                            logger.log(Level.FINE,
                                    "Sandbox already ignored by {0} ({1}); skipping",
                                    new Object[]{grandParentGitIgnore, entry});
                        }
                        return;
                    }
                } catch (IOException e) {
                    if (!silent && logger.isLoggable(Level.WARNING)) {
                        logger.log(Level.WARNING,
                                "Could not read " + grandParentGitIgnore + "; creating local .gitignore", e);
                    }
                }
            }
        }

        var gitIgnore = parent.resolve(GITIGNORE);
        if (Files.exists(gitIgnore)) {
            if (!silent && logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, "Git ignore file already exists: {0}", gitIgnore);
            }
            return;
        }
        try {
            Files.writeString(gitIgnore, SANDBOX_DIRECTORY + '/' + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            if (!silent && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO, "Created git ignore file: {0} (ignoring {1}/)",
                        new Object[]{gitIgnore, SANDBOX_DIRECTORY});
            }
        } catch (FileAlreadyExistsException e) {
            if (!silent && logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, "Git ignore file already exists: {0}", gitIgnore);
            }
        } catch (IOException e) {
            if (!silent && logger.isLoggable(Level.WARNING)) {
                logger.log(Level.WARNING,
                        "Could not create " + gitIgnore + "; sandbox contents may be tracked by git", e);
            }
        }
    }

    /**
     * Downloads a ZIP from {@code url} to a temporary file, validates that it is a ZIP archive,
     * and extracts every entry into {@code targetDirectory}. Rejects entries that would escape
     * the target directory (zip slip) and aborts if the cumulative uncompressed size exceeds
     * {@link #MAX_EXTRACTED_BYTES}. The running total is checked per buffer, so a single
     * oversized entry cannot exhaust the disk before the limit trips. Unix permission bits
     * stored in the archive are applied when the filesystem supports POSIX permissions.
     */
    private static void extractZip(URL url, Path targetDirectory) throws IOException {
        var connection = url.openConnection();
        connection.setConnectTimeout(ZIP_CONNECT_TIMEOUT_MILLIS);
        connection.setReadTimeout(ZIP_READ_TIMEOUT_MILLIS);
        connection.setRequestProperty("User-Agent", Product.BLD.toUserAgent(BldVersion.getVersion()));

        var tempDirectory = targetDirectory.getParent();
        var tempZip = Files.createTempFile(tempDirectory != null ? tempDirectory : targetDirectory,
                "sandbox", ".zip.tmp");
        try {
            downloadArchive(connection, tempZip);
            validateZipHeader(tempZip, url);
            var permissions = readZipPermissions(tempZip);
            extractZipEntries(tempZip, targetDirectory);
            applyZipPermissions(targetDirectory, permissions);
        } finally {
            Files.deleteIfExists(tempZip);
        }
    }

    private static void extractZipEntries(Path zipFile, Path targetDirectory) throws IOException {
        long totalExtracted = 0L;
        // Allocated once and reused for every entry; read() overwrites the buffer per call and
        // each entry is fully written before the next one begins.
        var buffer = new byte[8192];
        try (var in = Files.newInputStream(zipFile);
             var zipIn = new ZipInputStream(in)) {
            ZipEntry entry;
            while ((entry = zipIn.getNextEntry()) != null) {
                var name = entry.getName();
                if (name.isEmpty()) {
                    zipIn.closeEntry();
                    continue;
                }
                Path target;
                try {
                    target = targetDirectory.resolve(name).normalize();
                } catch (InvalidPathException e) {
                    throw new IOException("Invalid ZIP entry name: " + name, e);
                }
                if (!target.startsWith(targetDirectory)) {
                    throw new IOException("ZIP entry escapes target directory: " + name);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    var parent = target.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    try (var out = Files.newOutputStream(target,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE)) {
                        int read;
                        while ((read = zipIn.read(buffer)) != -1) {
                            totalExtracted += read;
                            if (totalExtracted > MAX_EXTRACTED_BYTES) {
                                throw new IOException("ZIP content exceeds maximum allowed extracted size ("
                                        + MAX_EXTRACTED_BYTES + " bytes)");
                            }
                            out.write(buffer, 0, read);
                        }
                    }
                }
                zipIn.closeEntry();
            }
        }
    }

    private static int findEndOfCentralDirectory(ByteBuffer tail) {
        for (int i = tail.limit() - 22; i >= 0; i--) {
            if (tail.getInt(i) == ZIP_END_OF_CENTRAL_DIRECTORY_SIGNATURE) {
                var commentLength = Short.toUnsignedInt(tail.getShort(i + 20));
                if (i + 22 + commentLength == tail.limit()) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String getDirectoryHash(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return "";
        }
        var manifest = new StringBuilder();
        // No FOLLOW_LINKS: symlinks hash as links, not as their targets.
        try (var stream = Files.walk(directory)) {
            var sortedPaths = stream.sorted().toList();
            for (Path path : sortedPaths) {
                manifest.append(toPortableString(directory.relativize(path))).append('|');
                if (Files.isSymbolicLink(path)) {
                    manifest.append("LINK:")
                            .append(toPortableString(Files.readSymbolicLink(path)))
                            .append('\n');
                } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    manifest.append(sha256(path)).append('\n');
                } else {
                    manifest.append("DIR\n");
                }
            }
        }
        return sha256(manifest.toString());
    }

    /**
     * Compiles a single {@code .gitignore} line into an equivalent regex matched against a
     * whole relative path. Returns {@code null} if the line is empty or cannot be parsed.
     */
    private static @Nullable Pattern gitIgnorePatternToRegex(String line) {
        var pattern = line;
        // A trailing '/' restricts the pattern to directories; every candidate is a directory,
        // so the marker can simply be dropped.
        while (pattern.endsWith("/")) {
            pattern = pattern.substring(0, pattern.length() - 1);
        }
        if (pattern.isEmpty()) {
            return null;
        }
        var anchored = pattern.startsWith("/");
        if (anchored) {
            pattern = pattern.substring(1);
        }
        var anyDepth = pattern.startsWith("**/");
        if (anyDepth) {
            pattern = pattern.substring(3);
        }
        // Slash presence must be evaluated before stripping "/**", because the suffix's slash
        // anchors the pattern even after the suffix is gone (e.g. ".sandbox/**" is anchored).
        var containsSlash = pattern.indexOf('/') >= 0;
        // "dir/**" ignores everything below dir; also treat dir itself as ignored, since callers
        // only care whether the directory's contents would be tracked.
        if (pattern.endsWith("/**")) {
            pattern = pattern.substring(0, pattern.length() - 3);
        }
        if (pattern.isEmpty()) {
            return null;
        }

        var regex = new StringBuilder(20);
        regex.append('^');
        // A leading "**/" always means "any depth"; otherwise an unanchored pattern without a
        // slash matches at any depth too.
        if (anyDepth || (!anchored && !containsSlash)) {
            regex.append("(?:.*/)?");
        }
        var i = 0;
        while (i < pattern.length()) {
            var c = pattern.charAt(i);
            if (c == '*') {
                if (i + 1 < pattern.length() && pattern.charAt(i + 1) == '*') {
                    var prevIsSlash = i > 0 && pattern.charAt(i - 1) == '/';
                    var nextIsSlash = i + 2 < pattern.length() && pattern.charAt(i + 2) == '/';
                    if (prevIsSlash && nextIsSlash) {
                        // "a/**/b" - zero or more directories between a and b. The preceding '/'
                        // is already in the regex, so append "(?:.*/)?" with no leading slash.
                        regex.append("(?:.*/)?");
                        i += 3; // skip "**/"
                        continue;
                    }
                    // Consecutive asterisks not forming a full "**" segment behave like a
                    // regular "*" and do not cross "/".
                    regex.append("[^/]*");
                    i += 2;
                    continue;
                }
                regex.append("[^/]*");
                i++;
            } else if (c == '?') {
                regex.append("[^/]");
                i++;
            } else if (c == '[') {
                var end = pattern.indexOf(']', i + 1);
                if (end > i) {
                    // Git negates a class with "[!...]"; Java uses "[^...]".
                    var cls = pattern.substring(i, end + 1);
                    regex.append(cls.startsWith("[!") ? "[^" + cls.substring(2) : cls);
                    i = end + 1;
                } else {
                    regex.append("\\[");
                    i++;
                }
            } else if (c == '\\' && i + 1 < pattern.length()) {
                regex.append(Pattern.quote(String.valueOf(pattern.charAt(i + 1))));
                i += 2;
            } else {
                if (".^$|+(){}".indexOf(c) >= 0) {
                    regex.append('\\');
                }
                regex.append(c);
                i++;
            }
        }
        regex.append('$');
        try {
            return Pattern.compile(regex.toString());
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    private static boolean hasUnversionedDependency(Collection<Dependency> dependencies) {
        for (var dependency : dependencies) {
            if (dependency.version().equals(VersionNumber.UNKNOWN)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether a {@code .gitignore} content already ignores {@code entry}. Matching is
     * performed per trimmed line against the entry directory and each of its ancestor
     * directories, honoring gitignore glob semantics: leading {@code /} anchoring, {@code **}
     * segments, trailing {@code /**}, {@code *} (which does not cross {@code /}), {@code ?},
     * character classes (including {@code [!...]} negation), and backslash escapes. A pattern
     * without a {@code /} matches at any depth. Comment lines ({@code #...}) and negations
     * ({@code !...}) are ignored rather than applied with last-match-wins semantics.
     *
     * @param content the {@code .gitignore} content
     * @param entry   the entry to look for, e.g. {@code lib/.sandbox/}
     * @return {@code true} if a line in {@code content} ignores {@code entry}
     */
    private static boolean isIgnoredByGitIgnore(String content, String entry) {
        var candidates = directoryCandidates(entry);
        if (candidates.isEmpty()) {
            return false;
        }
        for (var raw : content.split("\\R")) {
            var line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            var pattern = gitIgnorePatternToRegex(line);
            if (pattern == null) {
                continue;
            }
            for (var candidate : candidates) {
                if (pattern.matcher(candidate).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isZipHeader(byte[] header) {
        return header.length == 4
                && header[0] == 'P' && header[1] == 'K'
                && ((header[2] == 3 && header[3] == 4)
                || (header[2] == 5 && header[3] == 6)
                || (header[2] == 7 && header[3] == 8));
    }

    private static Set<PosixFilePermission> modeToPermissions(int mode) {
        var permissions = EnumSet.noneOf(PosixFilePermission.class);
        if ((mode & 0x100) != 0) {
            permissions.add(PosixFilePermission.OWNER_READ);
        }
        if ((mode & 0x80) != 0) {
            permissions.add(PosixFilePermission.OWNER_WRITE);
        }
        if ((mode & 0x40) != 0) {
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
        }
        if ((mode & 0x20) != 0) {
            permissions.add(PosixFilePermission.GROUP_READ);
        }
        if ((mode & 0x10) != 0) {
            permissions.add(PosixFilePermission.GROUP_WRITE);
        }
        if ((mode & 0x8) != 0) {
            permissions.add(PosixFilePermission.GROUP_EXECUTE);
        }
        if ((mode & 0x4) != 0) {
            permissions.add(PosixFilePermission.OTHERS_READ);
        }
        if ((mode & 0x2) != 0) {
            permissions.add(PosixFilePermission.OTHERS_WRITE);
        }
        if ((mode & 0x1) != 0) {
            permissions.add(PosixFilePermission.OTHERS_EXECUTE);
        }
        return permissions;
    }

    @SuppressFBWarnings("EXS_EXCEPTION_SOFTENING_NO_CONSTRAINTS")
    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    private static Map<String, Set<PosixFilePermission>> parseCentralDirectory(
            ByteBuffer centralDirectory) {
        var permissions = new HashMap<String, Set<PosixFilePermission>>();
        while (centralDirectory.remaining() >= 46) {
            var start = centralDirectory.position();
            if (centralDirectory.getInt(start) != ZIP_CENTRAL_DIRECTORY_SIGNATURE) {
                break;
            }
            var versionMadeBy = Short.toUnsignedInt(centralDirectory.getShort(start + 4));
            var nameLength = Short.toUnsignedInt(centralDirectory.getShort(start + 28));
            var extraLength = Short.toUnsignedInt(centralDirectory.getShort(start + 30));
            var commentLength = Short.toUnsignedInt(centralDirectory.getShort(start + 32));
            var externalAttributes = centralDirectory.getInt(start + 38);
            var recordLength = 46 + nameLength + extraLength + commentLength;
            if (recordLength > centralDirectory.remaining()) {
                break;
            }
            var host = versionMadeBy >>> 8;
            if (host == ZIP_UNIX_HOST || host == ZIP_OSX_HOST) {
                var mode = externalAttributes >>> 16;
                var fileType = mode & ZIP_UNIX_FILE_TYPE_MASK;
                if (mode != 0 && fileType != ZIP_UNIX_SYMLINK_TYPE) {
                    var nameBytes = new byte[nameLength];
                    centralDirectory.get(start + 46, nameBytes);
                    var name = new String(nameBytes, StandardCharsets.UTF_8);
                    var entryPermissions = modeToPermissions(mode);
                    if (!name.isEmpty() && !entryPermissions.isEmpty()) {
                        permissions.put(name, entryPermissions);
                    }
                }
            }
            centralDirectory.position(start + recordLength);
        }
        return permissions;
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer, long position)
            throws IOException {
        var pos = position;
        while (buffer.hasRemaining()) {
            var read = channel.read(buffer, pos);
            if (read < 0) {
                throw new EOFException("Unexpected end of ZIP archive");
            }
            pos += read;
        }
    }

    private static @Nullable ByteBuffer readZip64EndOfCentralDirectory(FileChannel channel,
                                                                       ByteBuffer tail,
                                                                       int eocd) throws IOException {
        if (eocd < 20) {
            return null;
        }
        var locatorOffset = eocd - 20;
        if (tail.getInt(locatorOffset) != ZIP64_END_OF_CENTRAL_DIRECTORY_LOCATOR_SIGNATURE) {
            return null;
        }
        var zip64Offset = tail.getLong(locatorOffset + 8);
        if (zip64Offset < 0 || zip64Offset > channel.size() - 56) {
            return null;
        }
        var zip64 = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
        readFully(channel, zip64, zip64Offset);
        if (zip64.getInt(0) != ZIP64_END_OF_CENTRAL_DIRECTORY_SIGNATURE) {
            return null;
        }
        return zip64;
    }

    private static Map<String, Set<PosixFilePermission>> readZipPermissions(Path zipFile)
            throws IOException {
        try (var channel = FileChannel.open(zipFile, StandardOpenOption.READ)) {
            var size = channel.size();
            if (size < 22) {
                return Map.of();
            }
            var tailSize = (int) Math.min(size, 22 + 65535);
            var tail = ByteBuffer.allocate(tailSize).order(ByteOrder.LITTLE_ENDIAN);
            readFully(channel, tail, size - tailSize);
            var eocd = findEndOfCentralDirectory(tail);
            if (eocd < 0) {
                return Map.of();
            }
            var centralDirectorySize = Integer.toUnsignedLong(tail.getInt(eocd + 12));
            var centralDirectoryOffset = Integer.toUnsignedLong(tail.getInt(eocd + 16));
            var totalEntries = Short.toUnsignedInt(tail.getShort(eocd + 10));
            if (centralDirectoryOffset == 0xFFFFFFFFL
                    || centralDirectorySize == 0xFFFFFFFFL
                    || totalEntries == 0xFFFF) {
                var zip64 = readZip64EndOfCentralDirectory(channel, tail, eocd);
                if (zip64 != null) {
                    centralDirectorySize = zip64.getLong(40);
                    centralDirectoryOffset = zip64.getLong(48);
                }
            }
            if (centralDirectorySize <= 0 || centralDirectorySize > MAX_CENTRAL_DIRECTORY_BYTES) {
                return Map.of();
            }
            var centralDirectory = ByteBuffer.allocate((int) centralDirectorySize)
                    .order(ByteOrder.LITTLE_ENDIAN);
            readFully(channel, centralDirectory, centralDirectoryOffset);
            centralDirectory.flip();
            return parseCentralDirectory(centralDirectory);
        }
    }

    /**
     * Extracts the recorded JVM version from a snapshot value of the form
     * {@code inputsHash:jvmVersion:directoryHash}, or {@code null} if the value does not have
     * that shape (e.g. it was written by an older format).
     */
    private static @Nullable String recordedJvmVersion(String snapshotValue) {
        var firstColon = snapshotValue.indexOf(':');
        if (firstColon < 0) {
            return null;
        }
        var secondColon = snapshotValue.indexOf(':', firstColon + 1);
        if (secondColon < 0) {
            return null;
        }
        return snapshotValue.substring(firstColon + 1, secondColon);
    }

    private static void requireValidExtensionName(String name) {
        if (!EXTENSION_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "extensionName must start and end with an alphanumeric character and "
                            + "contain only [A-Za-z0-9._-]: " + name);
        }
    }

    /**
     * Resolves the latest available version of the given dependency.
     *
     * @param dependency   the dependency to check
     * @param repositories the repositories to search
     * @return the latest version of the dependency
     * @throws NullPointerException     if {@code dependency} or {@code repositories} is
     *                                  {@code null}, or {@code repositories} contains {@code null}
     * @throws IllegalArgumentException if {@code repositories} is empty
     */
    public static Version resolveLatestVersion(Dependency dependency, List<Repository> repositories) {
        ObjectTools.requireNonNull(dependency, "dependency");
        ObjectTools.requireNotEmpty(repositories, REPOSITORIES);
        var resolver = new ParallelDependencyResolver(
                new VersionResolution(null), artifactRetriever, repositories);
        var latestVersions = resolver.resolveLatestVersions(List.of(dependency));

        return latestVersions.get(0);
    }

    /**
     * Overrides the JVM version supplier for testing; {@code null} restores the default.
     *
     * @param supplier the replacement supplier, or {@code null} to reset
     */
    static void setJvmVersionSupplier(@Nullable Supplier<String> supplier) {
        jvmVersionSupplier.set((supplier != null) ? supplier : () -> Runtime.version().toString());
    }

    private static String sha256(Path file) throws IOException {
        var digest = newSha256();
        try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String sha256(String text) {
        return HexFormat.of().formatHex(newSha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String toPortableString(Path path) {
        return path.toString().replace(File.separatorChar, '/');
    }

    private static void validateZipHeader(Path zipFile, URL url) throws IOException {
        try (var in = Files.newInputStream(zipFile)) {
            if (!isZipHeader(in.readNBytes(4))) {
                throw new IOException("Downloaded content is not a ZIP archive: " + url);
            }
        }
    }

    /**
     * Downloads the given dependencies using the provided repositories and a default
     * {@link VersionResolution}.
     *
     * @param dependencies the dependencies to resolve
     * @param repositories the repositories to resolve from
     * @return the sandbox directory containing the artifacts
     * @throws NullPointerException     if any argument is {@code null} or contains {@code null}
     *                                  elements, or if the JVM version supplier returns {@code null}
     * @throws IllegalArgumentException if any argument is empty or contains empty elements
     */
    public Path downloadDependencies(List<Dependency> dependencies, List<Repository> repositories) {
        ObjectTools.requireNotEmpty(dependencies, DEPENDENCIES);
        ObjectTools.requireNotEmpty(repositories, REPOSITORIES);
        return downloadDependencies(dependencies, repositories, new VersionResolution(null), (Path) null);
    }

    /**
     * Downloads the given dependencies using the provided repositories and version resolution.
     *
     * @param dependencies the dependencies to resolve
     * @param repositories the repositories to resolve from
     * @param resolution   the version resolution strategy
     * @return the sandbox directory containing the artifacts
     * @throws NullPointerException     if any argument is {@code null} or contains {@code null}
     *                                  elements, or if the JVM version supplier returns {@code null}
     * @throws IllegalArgumentException if any argument is empty or contains empty elements
     */
    public Path downloadDependencies(List<Dependency> dependencies,
                                     List<Repository> repositories,
                                     VersionResolution resolution) {
        ObjectTools.requireNotEmpty(dependencies, DEPENDENCIES);
        ObjectTools.requireNotEmpty(repositories, REPOSITORIES);
        ObjectTools.requireNonNull(resolution, "resolution");
        return downloadDependencies(dependencies, repositories, resolution, (Path) null);
    }

    /**
     * Downloads dependencies into the sandbox, optionally under a subdirectory.
     * <p>
     * Dependencies without an explicit version are resolved fresh on every call and are not
     * cached in the snapshot.
     *
     * @param dependencies the direct dependencies to resolve
     * @param repositories the repositories to resolve from
     * @param resolution   the version resolution strategy
     * @param subDirectory optional subdirectory within the extension sandbox; {@code null}
     *                     uses the extension root
     * @return the directory containing the artifacts
     * @throws NullPointerException     if any argument is {@code null} or contains {@code null}
     *                                  elements, or if the JVM version supplier returns {@code null}
     * @throws IllegalArgumentException if any argument is empty or contains empty elements, or
     *                                  if {@code subDirectory} resolves outside the extension sandbox
     * @throws IllegalStateException    if an existing download directory cannot be deleted
     * @throws UncheckedIOException     if the download directory cannot be created
     */
    @SuppressFBWarnings("EXS_EXCEPTION_SOFTENING_NO_CONSTRAINTS")
    public Path downloadDependencies(List<Dependency> dependencies,
                                     List<Repository> repositories,
                                     VersionResolution resolution,
                                     @Nullable Path subDirectory) {
        ObjectTools.requireNotEmpty(dependencies, DEPENDENCIES);
        ObjectTools.requireNotEmpty(repositories, REPOSITORIES);
        ObjectTools.requireNonNull(resolution, "resolution");

        var relative = relativeSubDirectory(subDirectory);
        var downloadDirectory = (relative != null)
                ? sandboxExtensionDirectory_.resolve(relative)
                : sandboxExtensionDirectory_;
        var snapshotKey = (relative != null)
                ? extensionName_ + '/' + toPortableString(relative)
                : extensionName_;
        var inputsHash = hashInputs(dependencies, repositories, resolution);
        var cacheable = !hasUnversionedDependency(dependencies);

        // Locking on the extension root serializes all downloads for one extension, which
        // guarantees no two snapshot keys touch the same directory concurrently.
        var lock = directoryLocks.computeIfAbsent(sandboxExtensionDirectory_, k -> new ReentrantLock());
        lock.lock();
        try {
            try {
                Files.createDirectories(sandboxDirectory_);
            } catch (IOException e) {
                throw new UncheckedIOException(SANDBOX_DIR_CREATE_ERROR + sandboxDirectory_, e);
            }
            ensureGitIgnore(sandboxDirectory_, silent_);
            cleanupStaleDirectories();

            if (!cacheable && !silent_ && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO,
                        "Skipping sandbox snapshot for ''{0}'': unversioned dependencies", snapshotKey);
            }
            if (cacheable && isSnapshotValid(snapshotKey, inputsHash, downloadDirectory)) {
                if (!silent_ && logger.isLoggable(Level.INFO)) {
                    logger.log(Level.INFO, "Reusing valid sandbox snapshot for ''{0}''", snapshotKey);
                }
                return downloadDirectory;
            } else if (project_.offline()) {
                throw new IllegalStateException(
                        "Project is offline; cannot download snapshot dependencies for '" + snapshotKey + "'");
            }
            var resolver = new ParallelDependencyResolver(resolution, artifactRetriever, repositories);
            var dependencySet = resolver.resolveAllDependencies(dependencies, Scope.compile, Scope.runtime);

            var stagingDirectory = createStagingDirectory(sandboxDirectory_);
            try {
                dependencySet.transferIntoDirectory(
                        resolution,
                        artifactRetriever,
                        repositories,
                        stagingDirectory.toFile(),
                        stagingDirectory.resolve("modules").toFile()
                );

                replaceDirectory(stagingDirectory, downloadDirectory);
                if (cacheable) {
                    saveSnapshot(snapshotKey, inputsHash, downloadDirectory);
                }
            } finally {
                deleteTemporaryDirectory(stagingDirectory);
            }
        } finally {
            lock.unlock();
        }

        return downloadDirectory;
    }

    /**
     * Downloads dependencies into the sandbox, optionally under a {@link File} subdirectory.
     *
     * @param dependencies the dependencies to resolve
     * @param repositories the repositories to resolve from
     * @param resolution   the version resolution strategy
     * @param subDirectory optional subdirectory within the extension sandbox; {@code null}
     *                     uses the extension root
     * @return the directory containing the artifacts
     * @throws NullPointerException     if any argument is {@code null} or contains {@code null}
     *                                  elements, or if the JVM version supplier returns {@code null}
     * @throws IllegalArgumentException if any argument is empty or contains empty elements, or
     *                                  if {@code subDirectory} resolves outside the extension sandbox
     * @throws IllegalStateException    if an existing download directory cannot be deleted
     * @throws UncheckedIOException     if the download directory cannot be created
     */
    public Path downloadDependencies(List<Dependency> dependencies,
                                     List<Repository> repositories,
                                     VersionResolution resolution,
                                     @Nullable File subDirectory) {
        ObjectTools.requireNotEmpty(dependencies, DEPENDENCIES);
        ObjectTools.requireNotEmpty(repositories, REPOSITORIES);
        ObjectTools.requireNonNull(resolution, "resolution");
        return downloadDependencies(dependencies, repositories, resolution,
                subDirectory != null ? subDirectory.toPath() : null);
    }

    /**
     * Downloads dependencies into the sandbox, optionally under a subdirectory.
     *
     * @param dependencies the dependencies to resolve
     * @param repositories the repositories to resolve from
     * @param subDirectory optional subdirectory within the extension sandbox; {@code null}
     *                     uses the extension root
     * @return the directory containing the artifacts
     * @throws NullPointerException     if any argument is {@code null} or contains {@code null}
     *                                  elements, or if the JVM version supplier returns {@code null}
     * @throws IllegalArgumentException if any argument is empty or contains empty elements, or
     *                                  if {@code subDirectory} resolves outside the extension sandbox
     * @throws IllegalStateException    if an existing download directory cannot be deleted
     * @throws UncheckedIOException     if the download directory cannot be created
     */
    public Path downloadDependencies(List<Dependency> dependencies,
                                     List<Repository> repositories,
                                     @Nullable Path subDirectory) {
        ObjectTools.requireNotEmpty(dependencies, DEPENDENCIES);
        ObjectTools.requireNotEmpty(repositories, REPOSITORIES);
        return downloadDependencies(dependencies, repositories, new VersionResolution(null), subDirectory);
    }

    /**
     * Downloads dependencies into the sandbox, optionally under a {@link File} subdirectory.
     *
     * @param dependencies the dependencies to resolve
     * @param repositories the repositories to resolve from
     * @param subDirectory optional subdirectory within the extension sandbox; {@code null}
     *                     uses the extension root
     * @return the directory containing the artifacts
     * @throws NullPointerException     if any argument is {@code null} or contains {@code null}
     *                                  elements, or if the JVM version supplier returns {@code null}
     * @throws IllegalArgumentException if any argument is empty or contains empty elements, or
     *                                  if {@code subDirectory} resolves outside the extension sandbox
     * @throws IllegalStateException    if an existing download directory cannot be deleted
     * @throws UncheckedIOException     if the download directory cannot be created
     */
    public Path downloadDependencies(List<Dependency> dependencies,
                                     List<Repository> repositories,
                                     @Nullable File subDirectory) {
        ObjectTools.requireNotEmpty(dependencies, DEPENDENCIES);
        ObjectTools.requireNotEmpty(repositories, REPOSITORIES);
        return downloadDependencies(dependencies, repositories, new VersionResolution(null),
                subDirectory != null ? subDirectory.toPath() : null);
    }

    /**
     * Downloads a ZIP file from the given URL and extracts it into the extension sandbox
     * directory.
     * <p>
     * Any existing content in the target directory is deleted first. The snapshot is
     * validated against the extension name, the URL, the provided {@code version}, the JVM
     * version, and the on-disk content of the target directory. Callers must change
     * {@code version} whenever the content served at {@code url} changes, so that the stale
     * extraction is invalidated.
     *
     * @param url     the URL of the ZIP file to download
     * @param version a version string for the ZIP content; changing it invalidates the snapshot
     * @return the directory containing the extracted content
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code version} is blank or contains {@code ':'}
     * @throws IllegalStateException    if the target directory cannot be deleted
     * @throws UncheckedIOException     if the ZIP cannot be downloaded or extracted
     * @since 1.6
     */
    public Path downloadZip(URL url, String version) {
        return downloadZip(url, version, (Path) null);
    }

    /**
     * Downloads a ZIP file from the given URL and extracts it into the extension sandbox,
     * optionally under a {@link Path} subdirectory.
     *
     * @param url          the URL of the ZIP file to download
     * @param version      a version string for the ZIP content; changing it invalidates the snapshot
     * @param subDirectory optional subdirectory within the extension sandbox; {@code null}
     *                     uses the extension root
     * @return the directory containing the extracted content
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code version} is blank or contains {@code ':'}, or
     *                                  if {@code subDirectory} resolves outside the extension sandbox
     * @throws IllegalStateException    if the target directory cannot be deleted
     * @throws UncheckedIOException     if the ZIP cannot be downloaded or extracted
     * @since 1.6
     */
    @SuppressFBWarnings("EXS_EXCEPTION_SOFTENING_NO_CONSTRAINTS")
    public Path downloadZip(URL url, String version, @Nullable Path subDirectory) {
        ObjectTools.requireNonNull(url, "url");
        var validatedVersion = TextTools.requireNotBlank(version, "version");
        if (validatedVersion.indexOf(':') >= 0) {
            throw new IllegalArgumentException("version must not contain ':': " + validatedVersion);
        }

        var relative = relativeSubDirectory(subDirectory);
        var downloadDirectory = (relative != null)
                ? sandboxExtensionDirectory_.resolve(relative)
                : sandboxExtensionDirectory_;
        var snapshotKey = (relative != null)
                ? extensionName_ + '/' + toPortableString(relative)
                : extensionName_;
        var inputsHash = hashZipInputs(url, validatedVersion);

        var lock = directoryLocks.computeIfAbsent(sandboxExtensionDirectory_, k -> new ReentrantLock());
        lock.lock();
        try {
            try {
                Files.createDirectories(sandboxDirectory_);
            } catch (IOException e) {
                throw new UncheckedIOException(SANDBOX_DIR_CREATE_ERROR + sandboxDirectory_, e);
            }
            ensureGitIgnore(sandboxDirectory_, silent_);
            cleanupStaleDirectories();

            if (isSnapshotValid(snapshotKey, inputsHash, downloadDirectory)) {
                if (!silent_ && logger.isLoggable(Level.INFO)) {
                    logger.log(Level.INFO, "Reusing valid sandbox snapshot for ''{0}''", snapshotKey);
                }
                return downloadDirectory;
            } else if (project_.offline()) {
                throw new IllegalStateException(
                        "Project is offline; cannot download snapshot ZIP archives for '" + snapshotKey + "'");
            }

            var stagingDirectory = createStagingDirectory(sandboxDirectory_);
            try {
                if (!silent_ && logger.isLoggable(Level.INFO)) {
                    logger.info("Downloading: " + url);
                }
                try {
                    extractZip(url, stagingDirectory);
                } catch (IOException e) {
                    throw new UncheckedIOException("Could not download or extract ZIP: " + url, e);
                }

                replaceDirectory(stagingDirectory, downloadDirectory);
                saveSnapshot(snapshotKey, inputsHash, downloadDirectory);
            } finally {
                deleteTemporaryDirectory(stagingDirectory);
            }
        } finally {
            lock.unlock();
        }

        return downloadDirectory;
    }

    /**
     * Downloads a ZIP file from the given URL and extracts it into the extension sandbox,
     * optionally under a {@link File} subdirectory.
     *
     * @param url          the URL of the ZIP file to download
     * @param version      a version string for the ZIP content; changing it invalidates the snapshot
     * @param subDirectory optional subdirectory within the extension sandbox; {@code null}
     *                     uses the extension root
     * @return the directory containing the extracted content
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code version} is blank or contains {@code ':'}, or
     *                                  if {@code subDirectory} resolves outside the extension sandbox
     * @throws IllegalStateException    if the target directory cannot be deleted
     * @throws UncheckedIOException     if the ZIP cannot be downloaded or extracted
     * @since 1.6
     */
    public Path downloadZip(URL url, String version, @Nullable File subDirectory) {
        return downloadZip(url, version, subDirectory != null ? subDirectory.toPath() : null);
    }

    /**
     * Returns the root sandbox directory.
     *
     * @return the path to {@code lib/.sandbox}
     */
    public Path getSandboxDirectory() {
        return sandboxDirectory_;
    }

    /**
     * Returns the root sandbox directory as a {@link File}.
     *
     * @return the root sandbox directory file
     */
    public File getSandboxDirectoryAsFile() {
        return sandboxDirectory_.toFile();
    }

    /**
     * Returns the extension-specific sandbox directory.
     *
     * @return the path to {@code lib/.sandbox/<extensionName>}
     */
    public Path getSandboxExtensionDirectory() {
        return sandboxExtensionDirectory_;
    }

    /**
     * Returns the extension-specific sandbox directory as a {@link File}.
     *
     * @return the extension sandbox directory file
     */
    public File getSandboxExtensionDirectoryAsFile() {
        return sandboxExtensionDirectory_.toFile();
    }

    private void cleanupStaleDirectories() {
        try (var entries = Files.newDirectoryStream(sandboxDirectory_)) {
            for (var entry : entries) {
                var fileName = entry.getFileName();
                if (fileName == null) {
                    continue;
                }
                var name = fileName.toString();
                if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
                        && (name.startsWith(".staging-") || name.startsWith(".backup-"))) {
                    deleteTemporaryDirectory(entry);
                }
            }
        } catch (IOException e) {
            if (!silent_ && logger.isLoggable(Level.WARNING)) {
                logger.log(Level.WARNING, "Could not clean stale sandbox directories", e);
            }
        }
    }

    private void deleteTemporaryDirectory(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try {
            deleteDirectory(directory);
        } catch (IllegalStateException e) {
            if (!silent_ && logger.isLoggable(Level.WARNING)) {
                logger.log(Level.WARNING,
                        "Could not delete sandbox temporary directory: " + directory, e);
            }
        }
    }

    private String hashInputs(Collection<Dependency> dependencies,
                              Collection<Repository> repositories,
                              VersionResolution resolution) {
        // Sort every section so caller iteration order does not affect the hash.
        var dependenciesSection = new TreeSet<String>();
        var exclusions = new TreeSet<String>();
        for (var dependency : dependencies) {
            exclusions.clear();
            for (var exclusion : dependency.exclusions()) {
                exclusions.add(exclusion.toString());
            }
            dependenciesSection.add(dependency + "|" + exclusions);
        }
        var repositoriesSection = new TreeSet<String>();
        for (var repository : repositories) {
            repositoriesSection.add(repository.toString());
        }

        var manifest = new StringBuilder(52);
        manifest.append("extension|").append(extensionName_).append('\n');
        for (var line : dependenciesSection) {
            manifest.append("dependency|").append(line).append('\n');
        }
        for (var line : repositoriesSection) {
            manifest.append("repository|").append(line).append('\n');
        }
        manifest.append("overrides|").append(new TreeMap<>(resolution.versionOverrides()))
                .append("\nboms|").append(new TreeMap<>(resolution.bomVersions())).append('\n');
        return sha256(manifest.toString());
    }

    private String hashZipInputs(URL url, String version) {
        var manifest = "extension|" + extensionName_ + '\n' +
                "zip|" + url.toExternalForm() + '\n' +
                "version|" + version + '\n';
        return sha256(manifest);
    }

    /**
     * @throws NullPointerException if the JVM version supplier returns {@code null}
     */
    private boolean isSnapshotValid(String snapshotKey, String inputsHash, Path directory) {
        if (!Files.exists(sandboxSnapshotFile_)) {
            if (!silent_ && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO,
                        "Invalidating sandbox snapshot for ''{0}'': no snapshot file", snapshotKey);
            }
            return false;
        }
        if (!Files.exists(directory)) {
            if (!silent_ && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO,
                        "Invalidating sandbox snapshot for ''{0}'': no sandbox directory", snapshotKey);
            }
            return false;
        }
        var snapshot = new Properties();
        try (var in = Files.newInputStream(sandboxSnapshotFile_)) {
            snapshot.load(in);
        } catch (IOException | IllegalArgumentException e) {
            if (!silent_ && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO,
                        "Invalidating sandbox snapshot for ''{0}'': snapshot file unreadable or malformed: {1}",
                        new Object[]{snapshotKey, e.getMessage()});
            }
            return false;
        }
        var expected = snapshot.getProperty(snapshotKey);
        if (expected == null) {
            if (!silent_ && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO,
                        "Invalidating sandbox snapshot for ''{0}'': no recorded entry", snapshotKey);
            }
            return false;
        }
        var currentJvm = jvmVersion();
        var prefix = inputsHash + ':' + currentJvm + ':';
        if (!expected.startsWith(prefix)) {
            var recordedJvm = recordedJvmVersion(expected);
            if (recordedJvm != null && !recordedJvm.equals(currentJvm)) {
                if (!silent_ && logger.isLoggable(Level.INFO)) {
                    logger.log(Level.INFO,
                            "Invalidating sandbox snapshot for ''{0}'': JVM version changed from {1} to {2}",
                            new Object[]{snapshotKey, recordedJvm, currentJvm});
                }
            } else {
                if (!silent_ && logger.isLoggable(Level.INFO)) {
                    logger.log(Level.INFO,
                            "Invalidating sandbox snapshot for ''{0}'': resolution inputs changed",
                            snapshotKey);
                }
            }
            return false;
        }
        try {
            if (!expected.equals(prefix + getDirectoryHash(directory))) {
                if (!silent_ && logger.isLoggable(Level.INFO)) {
                    logger.log(Level.INFO,
                            "Invalidating sandbox snapshot for ''{0}'': sandbox content changed",
                            snapshotKey);
                }
                return false;
            }
        } catch (IOException | UncheckedIOException e) {
            if (!silent_ && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO,
                        "Invalidating sandbox snapshot for ''{0}'': sandbox content unhashable: {1}",
                        new Object[]{snapshotKey, e.getMessage()});
            }
            return false;
        }
        return true;
    }

    /**
     * Returns the running JVM version used in the snapshot fingerprint.
     *
     * @return the JVM version string
     * @throws NullPointerException if the configured supplier returns {@code null}
     */
    String jvmVersion() {
        return Objects.requireNonNull(jvmVersionSupplier.get().get(), "jvmVersion supplier returned null");
    }

    private @Nullable Path relativeSubDirectory(@Nullable Path subDirectory) {
        if (subDirectory == null) {
            return null;
        }
        var root = sandboxExtensionDirectory_;
        var resolved = root.resolve(subDirectory).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException(
                    "subDirectory must be within the extension sandbox: " + subDirectory);
        }
        var relative = root.relativize(resolved);
        return relative.toString().isEmpty() ? null : relative;
    }

    /**
     * Replaces {@code targetDirectory} with {@code stagingDirectory}, restoring the previous
     * directory if the move fails.
     */
    @SuppressFBWarnings("EXS_EXCEPTION_SOFTENING_NO_CONSTRAINTS")
    private void replaceDirectory(Path stagingDirectory, Path targetDirectory) {
        var parent = targetDirectory.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.exists(targetDirectory)) {
                Files.move(stagingDirectory, targetDirectory);
                return;
            }
            var backupDirectory = Files.createTempDirectory(sandboxDirectory_, ".backup-");
            Files.delete(backupDirectory);
            Files.move(targetDirectory, backupDirectory);
            try {
                Files.move(stagingDirectory, targetDirectory);
            } catch (IOException e) {
                try {
                    Files.move(backupDirectory, targetDirectory);
                } catch (IOException restoreError) {
                    e.addSuppressed(restoreError);
                }
                throw new UncheckedIOException(SANDBOX_DIR_CREATE_ERROR + targetDirectory, e);
            }
            try {
                deleteDirectory(backupDirectory);
            } catch (IllegalStateException e) {
                if (!silent_ && logger.isLoggable(Level.WARNING)) {
                    logger.log(Level.WARNING,
                            "Could not delete sandbox backup directory: " + backupDirectory, e);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(SANDBOX_DIR_CREATE_ERROR + targetDirectory, e);
        }
    }

    /**
     * Records the fingerprint of a completed download. A read failure aborts (the
     * existing file is left untouched); a write failure is logged and swallowed so the
     * downloaded artifacts remain usable and the next run re-downloads.
     */
    private void saveSnapshot(String snapshotKey, String inputsHash, Path directory) {
        try {
            var value = snapshotValue(inputsHash, directory);
            IOTools.createDirs(sandboxDirectory_);
            snapshotLock.lock();
            try {
                var snapshot = new Properties();
                if (Files.exists(sandboxSnapshotFile_)) {
                    try (var in = Files.newInputStream(sandboxSnapshotFile_)) {
                        snapshot.load(in);
                    } catch (IllegalArgumentException e) {
                        if (!silent_ && logger.isLoggable(Level.WARNING)) {
                            logger.log(Level.WARNING,
                                    "Existing sandbox snapshot is malformed; replacing it", e);
                        }
                        snapshot.clear();
                    }
                }
                snapshot.setProperty(snapshotKey, value);
                writeSnapshot(snapshot);
            } finally {
                snapshotLock.unlock();
            }
            if (!silent_ && logger.isLoggable(Level.INFO)) {
                logger.log(Level.INFO, "Sandbox snapshot saved for ''{0}''", snapshotKey);
            }
        } catch (IOException e) {
            if (!silent_ && logger.isLoggable(Level.WARNING)) {
                logger.log(Level.WARNING,
                        "Could not save sandbox snapshot; next run will re-download", e);
            }
        }
    }

    private String snapshotValue(String inputsHash, Path directory) throws IOException {
        return inputsHash + ':' + jvmVersion() + ':' + getDirectoryHash(directory);
    }

    private void writeSnapshot(Properties snapshot) throws IOException {
        var temp = Files.createTempFile(sandboxDirectory_, "sandbox", ".snapshot.tmp");
        try {
            try (var out = Files.newOutputStream(temp)) {
                snapshot.store(out, "Sandbox snapshots");
            }
            try {
                Files.move(temp, sandboxSnapshotFile_, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, sandboxSnapshotFile_, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
