package me.champdev.weblock;

import java.net.URL;

public final class NuvioNetworkGuardTest {
    private static int failures;

    private static void blocked(String name, String value) throws Exception {
        try {
            NuvioNetworkGuard.validate(new URL(value));
            failures++;
            System.out.println("FAIL " + name + ": destination was allowed");
        } catch (SecurityException expected) {
            System.out.println("ok " + name);
        }
    }

    private static void allowed(String name, String value) throws Exception {
        try {
            NuvioNetworkGuard.validate(new URL(value));
            System.out.println("ok " + name);
        } catch (Exception error) {
            failures++;
            System.out.println("FAIL " + name + ": " + error.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        blocked("IPv4 loopback", "http://127.0.0.1/");
        blocked("RFC1918 private address", "http://192.168.1.1/");
        blocked("shared address space", "http://100.64.0.1/");
        blocked("link local", "http://169.254.1.1/");
        blocked("documentation address", "http://192.0.2.1/");
        blocked("IPv6 loopback", "http://[::1]/");
        blocked("IPv6 unique local", "http://[fc00::1]/");
        blocked("localhost name", "http://printer.localhost/");
        blocked("URL credentials", "https://user:pass@example.com/");
        blocked("non HTTP scheme", "file:///etc/passwd");
        allowed("public IPv4 literal", "https://8.8.8.8/");
        if (failures != 0) throw new AssertionError(failures + " network guard tests failed");
        System.out.println("all network guard tests pass");
    }
}
