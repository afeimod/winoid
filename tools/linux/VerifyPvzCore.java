import com.winoid.desktop.Arm64RuntimeFiles;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Execute the supplied PvZ using only the two minimal runtime ZIPs, without Ubuntu. */
public class VerifyPvzCore {
    public static void main(String[] args) throws Exception {
        Path assets = Path.of(args[0]), root = Path.of(args[1]), game = Path.of(args[2]).toAbsolutePath();
        for (String name : List.of("glibc", "support")) {
            Arm64RuntimeFiles.INSTANCE.extract(root.toFile(), Files.newInputStream(assets.resolve("arm64-linux/" + name + ".zip")),
                Files.readString(assets.resolve("arm64-linux/" + name + ".sha256")).trim());
        }
        Path lib = root.resolve("lib");
        ProcessBuilder builder = new ProcessBuilder(lib.resolve("ld-linux-aarch64.so.1").toString(), "--inhibit-cache",
            "--library-path", lib + ":" + game.resolve("lib"), "--preload", lib.resolve("winoid-sdl.so").toString(),
            game.resolve("pvz-portable").toString()).directory(game.toFile()).redirectError(root.resolve("pvz.log").toFile());
        Map<String,String> env = builder.environment(); env.clear();
        Path home = root.resolve("home"); Files.createDirectories(home);
        env.putAll(Map.of("HOME", home.toString(), "GCONV_PATH", lib.resolve("gconv").toString(),
            "SDL_VIDEODRIVER", "offscreen", "SDL_AUDIODRIVER", "dummy", "GALLIUM_DRIVER", "softpipe",
            "LIBGL_ALWAYS_SOFTWARE", "1", "MESA_SHADER_CACHE_DISABLE", "true", "LIBGL_DRIVERS_PATH", game.resolve("lib").toString(),
            "__EGL_VENDOR_LIBRARY_FILENAMES", game.resolve("egl.json").toString()));
        env.put("WINOID_APP_DIR", game.toString());
        env.put("WINOID_ARM64_ROOT", root.toString());
        Process child = builder.start();
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> frames = reader.submit(() -> {
                DataInputStream input = new DataInputStream(child.getInputStream());
                for (int count = 0; count < 3;) {
                    int width = Integer.reverseBytes(input.readInt()), height = Integer.reverseBytes(input.readInt());
                    int size = Integer.reverseBytes(input.readInt());
                    if (size < 0 || size > 640 * 480 * 4) throw new IOException("Invalid packet size " + size);
                    byte[] data = input.readNBytes(size); if (data.length != size) throw new EOFException();
                    if (width == 0 && height == 44100) continue;
                    if (width != 640 || height != 480 || size != width * height * 4) throw new IOException("Invalid video frame");
                    Files.write(root.resolve("pvz-frame.rgba"), data); count++;
                    if (count == 3) return count;
                }
                return 0;
            });
            if (frames.get(90, TimeUnit.SECONDS) != 3) throw new AssertionError("Missing video frames");
            System.out.println("PVZ_MINIMAL_RUNTIME_EXECUTED_WITHOUT_UBUNTU: 3 frames at 640x480");
        } finally {
            child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS); reader.shutdownNow();
        }
    }
}
