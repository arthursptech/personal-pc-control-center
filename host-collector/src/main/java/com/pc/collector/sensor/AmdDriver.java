package com.pc.collector.sensor;

import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinReg;
import java.util.ArrayList;

public record AmdDriver(String adrenalinVer, String driverBuild) {
    private static final String DISPLAY = "SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}";

    public static AmdDriver read() {
        var keys = new ArrayList<String>();
        keys.add("0000");
        for (String key : Advapi32Util.registryGetKeys(WinReg.HKEY_LOCAL_MACHINE, DISPLAY)) {
            if (key.matches("[0-9]{4}") && !key.equals("0000")) {
                keys.add(key);
            }
        }
        AmdDriver fallback = null;
        for (String key : keys) {
            var values = Advapi32Util.registryGetValues(WinReg.HKEY_LOCAL_MACHINE, DISPLAY + "\\" + key);
            String provider = String.valueOf(values.get("ProviderName"));
            String hardware = String.valueOf(values.get("MatchingDeviceId"));
            if (!provider.contains("AMD") && !provider.contains("Advanced Micro Devices")
                    && !hardware.toUpperCase(java.util.Locale.ROOT).contains("VEN_1002")
                    && !values.containsKey("RadeonSoftwareVersion")) {
                continue;
            }
            if (values.get("DriverVersion") instanceof String build && !build.isBlank()) {
                String version = values.get("RadeonSoftwareVersion") instanceof String release && !release.isBlank()
                        ? release : "unknown";
                var driver = new AmdDriver(version, build);
                if (String.valueOf(values.get("DriverDesc")).contains("9060 XT")) {
                    return driver;
                }
                if (fallback == null) {
                    fallback = driver;
                }
            }
        }
        return fallback;
    }

    public static AmdDriver refresh(AmdDriver previous) {
        try {
            var driver = read();
            return driver != null ? driver : previous;
        } catch (Win32Exception failure) {
            System.getLogger(AmdDriver.class.getName()).log(System.Logger.Level.WARNING,
                    "Could not read AMD display registry: {0}", failure.getMessage());
            return previous;
        }
    }
}
