package longhall.net;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import longhall.Brand;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.odyssey.mod.update.*;

public final class Handoff {
    private static final Map<String, String> installed = Map.of("minecraft", "1.21.11", "java", "21",
        "fabricloader", "0.19.3", "fabric-api", "0.141.6+1.21.11", "fabric-language-kotlin", "1.13.13+kotlin.2.4.10");

    private static boolean compatible(String id, String requirement) {
        try { return VersionPredicate.parse(requirement).test(Version.parse(installed.get(id))); }
        catch (Exception invalid) { throw new AssertionError(invalid); }
    }

    public static void main(String[] args) throws Exception {
        Path old = Path.of(args[0]), bridge = Path.of(args[1]), next = Path.of(args[2]);
        Path target = Files.copy(old, Path.of("odyssey-mod.jar").toAbsolutePath());
        var directory = UpdateApplier.directory(target);
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var signer = Signature.getInstance("Ed25519");
        byte[] fields = Files.readAllBytes(bridge.resolve("update.manifest"));
        signer.initSign(keys.getPrivate());
        signer.update(fields);
        byte[] signature = signer.sign();
        var manifest = UpdateManifest.verify(fields, signature, keys.getPublic());
        var checks = UpdateCompatibility.INSTANCE;
        assert checks.newer(manifest.version(), args[3]);
        assert checks.missing(manifest, installed) == null;
        byte[] jar = Files.readAllBytes(bridge.resolve("odyssey-mod.jar"));
        if (args[4].equals("cut")) {
            try {
                UpdateStager.stage(target, manifest, fields, signature, Offline.download(manifest, Arrays.copyOf(jar, jar.length / 2)),
                    path -> checks.verifyMetadata(path, manifest), () -> true);
                throw new AssertionError("Truncated download accepted");
            } catch (IOException expected) {
                assert Files.mismatch(old, target) == -1;
                assert !Files.exists(directory.resolve("pending.properties"));
                assert !Files.exists(directory.resolve("pending.jar"));
            }
        }
        boolean staged = UpdateStager.stage(target, manifest, fields, signature, Offline.download(manifest, jar),
            path -> checks.verifyMetadata(path, manifest), () -> true);
        assert staged && Files.mismatch(old, target) == -1;
        UpdateApplier.apply(target, keys.getPublic());
        assert Files.mismatch(target, bridge.resolve("odyssey-mod.jar")) == -1;
        assert Files.mismatch(old, directory.resolve("previous.jar")) == -1;

        var updater = new Update(target, "1.21.11", Brand.RELEASES, Brand.UPDATE_KEY, Handoff::compatible);
        assert (Brand.NAME + " updated to " + Brand.VERSION + ".").equals(updater.notice(Brand.VERSION));
        assert updater.notice(Brand.VERSION) == null;
        var release = updater.signed(Files.readAllBytes(next.resolve("update-1.21.11.manifest")),
            Files.readAllBytes(next.resolve("update-1.21.11.manifest.sig")));
        assert checks.newer(release.version(), Brand.VERSION);
        Path folder = Files.createDirectories(target.resolveSibling("." + Brand.ID + "-updates"));
        Files.copy(next.resolve("odyssey-1.21.11.jar"), folder.resolve(release.hash() + ".part"));
        var prepared = updater.prepare(release);
        prepared.helper().inheritIO();
        var playing = updater.playing();
        prepared.start();
        Thread.sleep(1500);
        assert playing.isOpen() && Files.mismatch(target, bridge.resolve("odyssey-mod.jar")) == -1;
    }
}
