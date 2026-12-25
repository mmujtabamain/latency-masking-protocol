package com.mmujtabamain.lmpmc.natives;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Fail-closed loader for the staged host {@code liblmpjni} built by {@code protocol/ffi/build_native.sh}.
 *
 * <p>Search order: the exact file in {@code -Dlmp.native.path}, {@code -Dlmp.native.dir} /
 * {@code -DlmpNativeDir} (or Gradle {@code -PlmpNativeDir}), {@code LMP_NATIVE_DIR}, then the staged
 * {@code examples/mc-mod/build/native/<platform>/} directory relative to the working directory and its parent. A
 * missing, unloadable or ABI-mismatched library is logged once and disables LMP preview instead of throwing into game
 * startup.</p>
 */
public final class NativeLoader
{
    private static final Logger LOGGER = LoggerFactory.getLogger("lmp-mc-native");

    private static boolean initialized;
    private static boolean available;
    private static String loadedPath = "";
    private static String failure = "not loaded";

    private NativeLoader() { }

    /** Returns whether the staged native library is loaded with the supported ABI. */
    public static synchronized boolean isAvailable()
    {
        initialize();
        return available;
    }

    public static synchronized String loadedPath()
    {
        initialize();
        return loadedPath;
    }

    public static synchronized String failureReason()
    {
        initialize();
        return failure;
    }

    /** Returns the platform key used by {@code build_native.sh} for the host. */
    public static String hostPlatform()
    {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String archKey;
        if (arch.equals("aarch64") || arch.equals("arm64"))
        {
            archKey = "aarch64";
        }
        else if (arch.equals("x86_64") || arch.equals("amd64"))
        {
            archKey = "x86_64";
        }
        else
        {
            archKey = arch;
        }
        if (os.contains("mac") || os.contains("darwin")) return "macos-" + archKey;
        if (os.contains("win")) return "windows-" + archKey;
        return "linux-" + archKey;
    }

    public static String hostLibraryName()
    {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) return "liblmpjni.dylib";
        if (os.contains("win")) return "lmpjni.dll";
        return "liblmpjni.so";
    }

    private static synchronized void initialize()
    {
        if (initialized) return;
        initialized = true;

        String platform = hostPlatform();
        String library = hostLibraryName();
        List<Path> candidates = candidates(platform, library);
        List<String> failures = new ArrayList<>();

        for (Path candidate : candidates)
        {
            if (candidate == null || !Files.isRegularFile(candidate)) continue;
            Path absolute = candidate.toAbsolutePath().normalize();
            try
            {
                System.load(absolute.toString());
                int abi = NativeLmp.abiVersion();
                if (abi != NativeLmp.ABI_VERSION)
                {
                    failures.add(absolute + ": ABI " + abi + " (expected " + NativeLmp.ABI_VERSION + ")");
                    break;
                }
                available = true;
                loadedPath = absolute.toString();
                failure = "";
                LOGGER.info("Loaded LMP native library {} (ABI {})", absolute, abi);
                return;
            }
            catch (Throwable error)
            {
                failures.add(absolute + ": " + error.getClass().getSimpleName()
                             + (error.getMessage() == null ? "" : " " + error.getMessage()));
            }
        }

        if (failures.isEmpty())
        {
            failure = "staged " + library + " not found for " + platform
                      + " (run protocol/ffi/build_native.sh or set -Dlmp.native.path)";
        }
        else
        {
            failure = String.join("; ", failures);
            if (failure.length() > 400) failure = failure.substring(0, 400);
        }
        available = false;
        LOGGER.warn("LMP native preview disabled: {}", failure);
    }

    private static List<Path> candidates(String platform, String library)
    {
        List<Path> candidates = new ArrayList<>();
        String explicit = System.getProperty("lmp.native.path");
        if (explicit != null && !explicit.isBlank())
        {
            candidates.add(Path.of(explicit.trim()));
            return candidates;
        }

        for (String property : new String[]{"lmp.native.dir", "lmpNativeDir"})
        {
            String dir = System.getProperty(property);
            if (dir != null && !dir.isBlank()) addDirCandidates(
                    candidates, Path.of(dir.trim()), platform,
                    library
            );
        }
        String env = System.getenv("LMP_NATIVE_DIR");
        if (env != null && !env.isBlank()) addDirCandidates(
                candidates, Path.of(env.trim()), platform,
                library
        );

        Path cwd = Path.of("").toAbsolutePath().normalize();
        addDirCandidates(candidates, cwd.resolve("build").resolve("native"), platform, library);
        addDirCandidates(
                candidates, cwd.resolve("examples").resolve("mc-mod").resolve("build")
                               .resolve("native"), platform, library
        );
        addDirCandidates(
                candidates, cwd.resolve("..").resolve("build").resolve("native").normalize(),
                platform, library
        );
        addDirCandidates(
                candidates, cwd.resolve("..").resolve("..").resolve("build").resolve("native")
                               .normalize(), platform, library
        );
        addDirCandidates(
                candidates, cwd.resolve("..").resolve("examples").resolve("mc-mod").resolve("build")
                               .resolve("native").normalize(), platform, library
        );
        addDirCandidates(
                candidates, cwd.resolve("..").resolve("..").resolve("examples").resolve("mc-mod")
                               .resolve("build").resolve("native").normalize(), platform, library
        );
        return candidates;
    }

    private static void addDirCandidates(List<Path> candidates, Path dir, String platform,
                                         String library)
    {
        if (dir == null) return;
        candidates.add(dir.resolve(library));
        candidates.add(dir.resolve(platform).resolve(library));
    }
}
