package org.odyssey.mod.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Download and validate before committing a transaction; callers launch the helper only on success. */
public final class UpdateStager {
    private UpdateStager() {}

    public static boolean stage(Path target, UpdateManifest manifest, byte[] bytes, byte[] signature,
                                UpdateTransport transport, Consumer<Path> verifyMetadata,
                                BooleanSupplier commitAllowed) throws Exception {
        Path directory = UpdateApplier.directory(target);
        UpdateApplier.validatePaths(target, directory);
        try (var channel = FileChannel.open(directory.resolve("lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Another update is being prepared");
            if (Files.exists(directory.resolve("pending.properties"))) throw new IOException("An update is already pending");
            Path staged = directory.resolve("pending.jar");
            fetch(manifest, staged, transport, verifyMetadata);
            // Observe cancellation after slow work, immediately before the commit point.
            if (!commitAllowed.getAsBoolean()) {
                Files.delete(staged);
                return false;
            }
            commit(target, directory, bytes, signature);
            return true;
        }
    }

    public static boolean replace(Path target, String waiting, UpdateManifest manifest, byte[] bytes, byte[] signature,
                                  UpdateTransport transport, Consumer<Path> verifyMetadata,
                                  BooleanSupplier commitAllowed) throws Exception {
        Path directory = UpdateApplier.directory(target);
        UpdateApplier.validatePaths(target, directory);
        Path next = Files.createTempFile(directory, "next-", ".jar");
        try {
            fetch(manifest, next, transport, verifyMetadata);
            try (var channel = FileChannel.open(directory.resolve("lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE); var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("Another updater owns this transaction");
                Path journal = directory.resolve("pending.properties");
                if (!commitAllowed.getAsBoolean() || !Files.exists(journal)
                        || !waiting.equals(UpdateApplier.load(journal).getProperty("transactionId"))) return false;
                Files.delete(journal);
                Files.move(next, directory.resolve("pending.jar"), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                commit(target, directory, bytes, signature);
                return true;
            }
        } finally {
            Files.deleteIfExists(next);
        }
    }

    private static void fetch(UpdateManifest manifest, Path jar, UpdateTransport transport,
                              Consumer<Path> verifyMetadata) throws Exception {
        transport.download(manifest.jarUrl(), jar, manifest.size());
        manifest.verifyJar(jar);
        verifyMetadata.accept(jar);
    }

    private static void commit(Path target, Path directory, byte[] bytes, byte[] signature) throws Exception {
        UpdateApplier.atomicWrite(directory.resolve("update.manifest"), bytes);
        UpdateApplier.atomicWrite(directory.resolve("update.manifest.sig"), signature);
        var properties = new Properties();
        properties.setProperty("target", target.toString());
        properties.setProperty("previousSha256", UpdateManifest.digest(target));
        properties.setProperty("transactionId", UUID.randomUUID().toString());
        var journal = new ByteArrayOutputStream();
        properties.store(journal, "Odyssey pending update");
        UpdateApplier.atomicWrite(directory.resolve("pending.properties"), journal.toByteArray());
    }
}
