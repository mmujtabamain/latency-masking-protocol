package com.mmujtabamain.lmpmc;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Guards against placing helper interfaces in a mixin-owned package. */
class MixinPackageTest
{
    @Test
    void clientMixinPackageContainsOnlyDeclaredMixins() throws Exception
    {
        assertMixinPackageOnlyContainsDeclaredMixins(
                "src/client/java/com/mmujtabamain/lmpmc/client/mixin",
                "src/client/resources/lmp-mc.client.mixins.json"
        );
    }

    @Test
    void mainMixinPackageContainsOnlyDeclaredMixins() throws Exception
    {
        assertMixinPackageOnlyContainsDeclaredMixins(
                "src/main/java/com/mmujtabamain/lmpmc/mixin",
                "src/main/resources/lmp-mc.mixins.json"
        );
    }

    private static void assertMixinPackageOnlyContainsDeclaredMixins(String sourceDir,
                                                                     String configPath) throws Exception
    {
        String config = Files.readString(Path.of(configPath));
        List<String> sourceNames;
        try (Stream<Path> files = Files.list(Path.of(sourceDir)))
        {
            sourceNames = files.map(path -> path.getFileName().toString())
                               .filter(name -> name.endsWith(".java"))
                               .map(name -> name.substring(0, name.length() - ".java".length()))
                               .sorted()
                               .toList();
        }
        assertFalse(sourceNames.isEmpty(), "expected mixin sources in " + sourceDir);
        for (String name : sourceNames)
        {
            assertTrue(
                    config.contains("\"" + name + "\""),
                    name + " is in mixin package " + sourceDir
                    + " but is not declared in " + configPath
                    + "; helpers referenced directly must live outside the mixin package"
            );
        }
    }
}
