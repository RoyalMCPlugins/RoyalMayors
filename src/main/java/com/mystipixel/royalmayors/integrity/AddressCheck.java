package com.mystipixel.royalmayors.integrity;

import com.mystipixel.royalmayors.config.Settings;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Decides whether the per-address ballot cap applies, and hashes the address when it does.
 *
 * <p>In {@code auto} mode the cap turns itself off when addresses cannot tell players apart: a private or
 * loopback address (a proxy without forwarding), or most online players sharing one address (Geyser, a
 * shared gateway). A handful of accounts on one home address does not count as shared: that is the case
 * the cap exists for. Sharing is judged from the players seen over the last day, not only who is online, so a
 * group of alts online at a quiet hour cannot switch the cap off. The hash is stored even while the cap is off, so the audit still shows clusters.
 * Playtime, account age and EconGuard still apply.
 */
public final class AddressCheck {

    private final Logger logger;
    private IpHasher hasher;
    private static final long WINDOW_MS = 24L * 60 * 60 * 1000;

    private volatile boolean crowded;
    /** Everyone seen in the last day: the address they were last seen on, and when. Main thread. */
    private final Map<java.util.UUID, Seen> seen = new HashMap<>();
    private record Seen(String address, long at) {
    }
    private static final long WARM_UP_MS = 60L * 60 * 1000;
    private long firstSurvey = -1;
    private boolean warnedPrivate;

    /** The hash to store with a ballot, and whether the per-address cap is enforced for it. */
    public record Result(String hash, boolean enforce) {
        static final Result NONE = new Result(null, false);
    }

    public AddressCheck(Logger logger) {
        this.logger = logger;
    }

    public void setHasher(IpHasher hasher) {
        this.hasher = hasher;
    }

    /** Main thread, every few seconds: notice when too many online players share one address. */
    public void survey(Settings settings) {
        survey(settings, Bukkit.getOnlinePlayers(), System.currentTimeMillis());
    }

    void survey(Settings settings, java.util.Collection<? extends Player> online, long now) {
        if (firstSurvey < 0) {
            firstSurvey = now;
        }
        for (Player player : online) {
            InetAddress address = address(player);
            seen.put(player.getUniqueId(), new Seen(address == null ? null
                    : Arrays.toString(IpHasher.normalise(address)), now));
        }
        seen.values().removeIf(s -> now - s.at() > WINDOW_MS);
        // just after a start the record is short, so a handful of alts could look like most of the server: until
        // it has run an hour, sharing also needs twice the threshold seen
        boolean warm = now - firstSurvey >= WARM_UP_MS;
        boolean shared = shared(settings.sharedAddressThreshold) && (warm || seen.size() >= 2 * settings.sharedAddressThreshold);
        if (shared != crowded && settings.ipCheck == Settings.IpCheck.AUTO) {
            String line = shared
                    ? "Most players seen in the last day share one address, so the per-address ballot cap is off until "
                    + "that changes (behind a proxy, turn on IP forwarding). Set address-check.mode to on or off to "
                    + "decide yourself."
                    : "Players no longer share one address; the per-address ballot cap is on again.";
            logger.warning(line);
            for (Player player : online) {
                if (player.hasPermission("royalmayors.admin.audit")) {
                    player.sendMessage("[RoyalMayors] " + line);
                }
            }
        }
        crowded = shared;
    }

    // shared only when one address holds the threshold and 80 % or more of everyone seen in the window
    private boolean shared(int threshold) {
        Map<String, Integer> groups = new HashMap<>();
        int biggest = 0;
        for (Seen s : seen.values()) {
            if (s.address() != null) {
                biggest = Math.max(biggest, groups.merge(s.address(), 1, Integer::sum));
            }
        }
        return biggest >= threshold && biggest * 5 >= seen.size() * 4;
    }

    /** Whether the cap is currently off because addresses are shared. */
    public boolean crowded() {
        return crowded;
    }

    /** Main thread: the hash to store with this player's ballot, and whether the cap applies to it. */
    public Result check(Player player, long electionId, Settings settings) {
        if (settings.ipCheck == Settings.IpCheck.OFF || hasher == null) {
            return Result.NONE;
        }
        if (player.hasPermission("royalmayors.bypass.address")) {
            return Result.NONE;
        }
        InetAddress address = address(player);
        if (address == null) {
            return Result.NONE;
        }
        String hash = hasher.hash(electionId, address);
        if (settings.ipCheck == Settings.IpCheck.AUTO) {
            if (crowded) {
                return new Result(hash, false);
            }
            if (IpHasher.shared(address)) {
                if (!warnedPrivate) {
                    warnedPrivate = true;
                    logger.warning("Players connect from private or loopback addresses, so the per-address ballot cap "
                            + "is off for them. Behind a proxy, turn on IP forwarding.");
                }
                return new Result(hash, false);
            }
        }
        return new Result(hash, true);
    }

    private static InetAddress address(Player player) {
        InetSocketAddress socket = player.getAddress();
        return socket == null ? null : socket.getAddress();
    }
}
