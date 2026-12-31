import org.lwjgl.util.tinyfd.TinyFileDialogs;

public final class CompatDialogProbe {
    public static void main(String[] args) {
        String version=TinyFileDialogs.tinyfd_getGlobalChar("tinyfd_version");
        if(version==null || version.isBlank()) throw new AssertionError("TinyFD dependency JNI unavailable");
        boolean result=TinyFileDialogs.tinyfd_messageBox("GLFW error 65543",
            "EGL: Failed to create context: injected regression test", "ok", "error", true);
        if(result) throw new AssertionError("Headless dialog must not approve an action");
        System.out.println("TINYFD_COMPAT_TESTS_PASSED version="+version);
    }
}
