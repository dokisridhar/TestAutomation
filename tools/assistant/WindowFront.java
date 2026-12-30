import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.DWORD;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.ptr.IntByReference;

/** Which program is in front, and bringing one there. Java has no call for another program's windows. */
final class WindowFront {
    static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    static boolean isFront(String pid) throws Exception {
        if (WINDOWS) {
            HWND front = User32.INSTANCE.GetForegroundWindow();
            return front != null && processOf(front) == Long.parseLong(pid);
        }
        return Assistant.sh("osascript", "-e", "tell application \"System Events\" to unix id of first process whose frontmost is true").equals(pid);
    }

    static void bring(String pid) throws Exception {
        if (!WINDOWS) {
            Assistant.sh("osascript", "-e", "tell application \"System Events\" to set frontmost of (first process whose unix id is " + pid + ") to true");
            return;
        }
        User32 user = User32.INSTANCE;
        long wanted = Long.parseLong(pid);
        HWND[] found = { null };
        user.EnumWindows((window, data) -> { // topmost first
            if (processOf(window) != wanted || !user.IsWindowVisible(window)) return true;
            found[0] = window;
            return false;
        }, null);
        if (found[0] == null) return;
        WinUser.WINDOWPLACEMENT placement = new WinUser.WINDOWPLACEMENT();
        user.GetWindowPlacement(found[0], placement);
        if (placement.showCmd == WinUser.SW_SHOWMINIMIZED) user.ShowWindow(found[0], WinUser.SW_RESTORE);
        // Windows lets only the program in front hand the front on, so join its input queue for the moment.
        HWND front = user.GetForegroundWindow();
        DWORD ours = new DWORD(Kernel32.INSTANCE.GetCurrentThreadId());
        DWORD theirs = front == null ? ours : new DWORD(user.GetWindowThreadProcessId(front, null));
        boolean joined = !theirs.equals(ours) && user.AttachThreadInput(ours, theirs, true);
        try {
            user.BringWindowToTop(found[0]);
            user.SetForegroundWindow(found[0]);
        } finally {
            if (joined) user.AttachThreadInput(ours, theirs, false);
        }
    }

    private static long processOf(HWND window) {
        IntByReference process = new IntByReference();
        User32.INSTANCE.GetWindowThreadProcessId(window, process);
        return process.getValue();
    }
}
