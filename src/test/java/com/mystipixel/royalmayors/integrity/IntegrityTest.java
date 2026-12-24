package com.mystipixel.royalmayors.integrity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntegrityTest {

    @Test
    void ipv6IsCutToSlash64AndMappedIpv4Unwrapped(@TempDir Path dir) throws Exception {
        IpHasher h = IpHasher.fromFile(dir.resolve("key.txt"));
        String a = h.hash(7, InetAddress.getByName("2001:db8:1:2:aaaa::1"));
        String b = h.hash(7, InetAddress.getByName("2001:db8:1:2:bbbb::9"));
        String c = h.hash(7, InetAddress.getByName("2001:db8:1:3::1"));
        assertEquals(a, b);
        assertNotEquals(a, c);
        assertEquals(h.hash(7, InetAddress.getByName("203.0.113.5")), h.hash(7, InetAddress.getByName("::ffff:203.0.113.5")));
    }

    @Test
    void hashesDifferPerElectionAndKey(@TempDir Path dir) throws Exception {
        IpHasher h = IpHasher.fromFile(dir.resolve("key.txt"));
        IpHasher same = IpHasher.fromFile(dir.resolve("key.txt"));
        IpHasher other = IpHasher.fromFile(dir.resolve("other.txt"));
        InetAddress ip = InetAddress.getByName("198.51.100.20");
        assertEquals(h.hash(1, ip), same.hash(1, ip));
        assertNotEquals(h.hash(1, ip), h.hash(2, ip));
        assertNotEquals(h.hash(1, ip), other.hash(1, ip));
        assertFalse(h.hash(1, ip).contains("198"));
    }

    @Test
    void sharedAddressesAreRecognised() throws Exception {
        for (String ip : new String[]{"127.0.0.1", "10.0.0.5", "192.168.1.180", "172.16.3.3", "100.64.1.1", "::1",
                "fd00::1", "fe80::1"}) {
            assertTrue(IpHasher.shared(InetAddress.getByName(ip)), ip);
        }
        assertFalse(IpHasher.shared(InetAddress.getByName("203.0.113.5")));
        assertFalse(IpHasher.shared(InetAddress.getByName("2001:db8::1")));
    }

    @Test
    void requirementsCompareNumbersAndText() {
        Requirement r = Requirement.parse("%ecoskills_total_level% >= 25");
        assertEquals("%ecoskills_total_level%", r.left());
        assertTrue(r.test("25", "25"));
        assertTrue(r.test("1,200", "25"));
        assertFalse(r.test("24", "25"));
        assertFalse(r.test("not a number", "25"));
        assertTrue(Requirement.parse("%rank% == gold").test("Gold", "gold"));
    }

    private static org.bukkit.entity.Player player(String ip) throws Exception {
        java.util.UUID id = java.util.UUID.randomUUID();
        java.net.InetSocketAddress socket = new java.net.InetSocketAddress(InetAddress.getByName(ip), 25565);
        return (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                IntegrityTest.class.getClassLoader(), new Class<?>[]{org.bukkit.entity.Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getAddress" -> socket;
                    case "hasPermission" -> false;
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static com.mystipixel.royalmayors.config.Settings settings() throws Exception {
        org.bukkit.configuration.file.YamlConfiguration yaml = new org.bukkit.configuration.file.YamlConfiguration();
        yaml.loadFromString("address-check:\n  mode: auto\n  auto-off-when-shared-by: 8\n");
        return new com.mystipixel.royalmayors.config.Settings(yaml, java.util.logging.Logger.getLogger("test"));
    }

    @Test
    void altsOnlineAtAQuietHourDoNotSwitchTheCapOff() throws Exception {
        AddressCheck check = new AddressCheck(java.util.logging.Logger.getLogger("test"));
        var settings = settings();
        long t = 1_000_000_000L;
        // earlier in the day, 20 players from 20 homes
        java.util.List<org.bukkit.entity.Player> regulars = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            regulars.add(player("198.51.100." + (i + 1)));
        }
        check.survey(settings, regulars, t);
        // late at night: 8 alts on one address and 2 others
        java.util.List<org.bukkit.entity.Player> night = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            night.add(player("203.0.113.9"));
        }
        night.add(player("192.0.2.1"));
        night.add(player("192.0.2.2"));
        check.survey(settings, night, t + 6 * 3_600_000L);
        assertFalse(check.crowded());
    }

    @Test
    void aSharedGatewayStillSwitchesTheCapOff() throws Exception {
        AddressCheck check = new AddressCheck(java.util.logging.Logger.getLogger("test"));
        var settings = settings();
        java.util.List<org.bukkit.entity.Player> all = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            all.add(player("203.0.113.9"));
        }
        all.add(player("192.0.2.1"));
        check.survey(settings, all, 1_000L);
        assertTrue(check.crowded());
    }

    @Test
    void aFewAltsJustAfterAStartDoNotSwitchTheCapOff() throws Exception {
        AddressCheck check = new AddressCheck(java.util.logging.Logger.getLogger("test"));
        var settings = settings();
        java.util.List<org.bukkit.entity.Player> night = new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) {
            night.add(player("203.0.113.9"));
        }
        night.add(player("192.0.2.1"));
        check.survey(settings, night, 1_000L);
        assertFalse(check.crowded());
        // an hour later the same group still dominates the whole day's record, so it counts as shared
        check.survey(settings, night, 1_000L + 3_600_000L);
        assertTrue(check.crowded());
    }
}
