package local.printing;

import java.io.IOException;
import java.nio.file.*;

enum UsbPresence {
    PRESENT, ABSENT, UNKNOWN;

    static UsbPresence read(String root, String serial) {
        if (serial == null || serial.isBlank() || root == null || root.isBlank()) return UNKNOWN;
        boolean foundBus = false;
        try (var devices = Files.newDirectoryStream(Path.of(root, "bus", "usb", "devices"))) {
            for (Path device : devices) {
                Path serialFile = device.resolve("serial");
                if (Files.notExists(serialFile)) continue;
                String observed = Files.readString(serialFile).strip();
                if (serial.equals(observed)) return PRESENT;
                if (device.getFileName().toString().matches("usb[0-9]+")) foundBus = true;
            }
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            return UNKNOWN;
        }
        return foundBus ? ABSENT : UNKNOWN;
    }
}
