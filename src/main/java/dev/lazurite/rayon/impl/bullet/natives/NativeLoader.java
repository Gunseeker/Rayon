package dev.lazurite.rayon.impl.bullet.natives;

import com.jme3.system.JmeSystem;
import com.jme3.system.NativeLibraryLoader;
import dev.lazurite.rayon.impl.Rayon;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class NativeLoader {
    private static boolean loaded;

    private NativeLoader() {}

    public static synchronized void load() {
        if (loaded) {
            return;
        }

        var platform = JmeSystem.getPlatform();
        String build = platform.name().equals("Linux_ARM64") ? "Debug" : "Release";
        String extension = switch (platform) {
            case Windows32, Windows64 -> "bulletjme.dll";
            case Android_ARM7, Android_ARM8, Linux_ARM32, Linux_ARM64, Linux32, Linux64 -> "libbulletjme.so";
            case MacOSX32, MacOSX64, MacOSX_ARM64 -> "libbulletjme.dylib";
            default -> throw new IllegalStateException("Rayon has no Bullet native for " + platform);
        };
        String fileName = platform.name() + build + "Sp_" + extension;

        try (var resource = NativeLoader.class.getResourceAsStream("/assets/natives/" + fileName)) {
            if (resource == null) {
                throw new IOException("Missing packaged native " + fileName);
            }
            byte[] binary = resource.readAllBytes();
            byte[] contentHash = sha256(binary);
            Path directory = FMLPaths.GAMEDIR.get().resolve("natives/rayon")
                    .resolve(HexFormat.of().formatHex(contentHash));
            Files.createDirectories(directory);

            Path destination = directory.resolve(fileName);
            if (!Files.isRegularFile(destination) || !MessageDigest.isEqual(contentHash, sha256(Files.readAllBytes(destination)))) {
                Path temporary = Files.createTempFile(directory, "bulletjme-", ".tmp");
                try {
                    Files.write(temporary, binary);
                    try {
                        Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }

            NativeLibraryLoader.loadLibbulletjme(true, directory.toFile(), build, "Sp");
            loaded = true;
            Rayon.LOGGER.info("Loaded Rayon Bullet native {}", fileName);
        } catch (IOException | LinkageError | RuntimeException e) {
            throw new IllegalStateException("Unable to load Rayon Bullet native " + fileName, e);
        }
    }

    private static byte[] sha256(byte[] binary) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(binary);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 is required by Java", e);
        }
    }
}

