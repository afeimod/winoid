import com.winoid.desktop.Arm64RuntimeFiles;
import com.winoid.desktop.LinuxRuntimeImage;
import java.io.*;
import java.nio.file.*;
import org.json.*;

/** Exercise the production streaming extractor on the final shipped image. */
public class VerifyLinuxImage {
    public static void main(String[] args) throws Exception {
        Path assets = Path.of(args[0]), destination = Path.of(args[1]);
        JSONObject manifest = new JSONObject(Files.readString(assets.resolve("linux-arm64/runtime.json")));
        LinuxRuntimeImage.INSTANCE.deleteTree(destination.toFile());
        Files.createDirectories(destination);
        JSONArray archives = manifest.getJSONArray("archives");
        for (int i = 0; i < archives.length(); i++) {
            JSONObject archive = archives.getJSONObject(i);
            LinuxRuntimeImage.INSTANCE.extract(destination.toFile(), assets.resolve("linux-arm64/" + archive.getString("file")).toFile(), archive.getString("sha256"), archive.getLong("unpackedSize"));
        }
        Path core = destination.resolve(manifest.getString("coreDirectory"));
        for (String name : new String[]{"glibc", "support"}) {
            Arm64RuntimeFiles.INSTANCE.extract(core.toFile(), Files.newInputStream(assets.resolve("arm64-linux/" + name + ".zip")), manifest.getJSONObject("core").getString(name));
        }
        if (!destination.resolve("bin/bash").toFile().canExecute() || !core.resolve("bin/sh").toFile().canExecute()) throw new AssertionError("Missing executable shells");
        Files.writeString(destination.resolve(".winoid-ready"), manifest.getString("imageId") + "\n");
        System.out.println("PRODUCTION_LINUX_IMAGE_EXTRACTED=" + destination);
    }
}
