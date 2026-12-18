package org.edu_sharing.spring.security.server.oauth2.cimd;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.List;

/**
 * The special-use addresses (RFC 6890) a client document must never be fetched from: loopback, private, link-local, carrier-grade NAT,
 * multicast, unspecified, documentation and reserved ranges of IPv4, and loopback, unspecified, unique local, link-local, multicast,
 * translation and documentation ranges of IPv6. Java presents an IPv4-mapped IPv6 address ({@code ::ffff:a.b.c.d}) as the IPv4 address it
 * embeds, so it is judged as that address.
 */
final class SpecialUseAddresses {

    private record Prefix(byte[] address, int bits) {
        boolean contains(byte[] candidate) {
            if (candidate.length != address.length) {
                return false;
            }
            int fullBytes = bits / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (candidate[i] != address[i]) {
                    return false;
                }
            }
            int rest = bits % 8;
            if (rest == 0) {
                return true;
            }
            int mask = (0xFF << (8 - rest)) & 0xFF;
            return (candidate[fullBytes] & mask) == (address[fullBytes] & mask);
        }
    }

    private static Prefix v4(String address, int bits) {
        return new Prefix(bytes(address), bits);
    }

    private static Prefix v6(String address, int bits) {
        return new Prefix(bytes(address), bits);
    }

    private static byte[] bytes(String literal) {
        try {
            // a literal never triggers a lookup
            return InetAddress.getByName(literal).getAddress();
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final List<Prefix> IPV4 = List.of(
            v4("0.0.0.0", 8),         // this network, unspecified
            v4("10.0.0.0", 8),        // private
            v4("100.64.0.0", 10),     // carrier-grade NAT
            v4("127.0.0.0", 8),       // loopback
            v4("169.254.0.0", 16),    // link-local
            v4("172.16.0.0", 12),     // private
            v4("192.0.0.0", 24),      // IETF protocol assignments
            v4("192.0.2.0", 24),      // documentation
            v4("192.88.99.0", 24),    // 6to4 relay anycast
            v4("192.168.0.0", 16),    // private
            v4("198.18.0.0", 15),     // benchmarking
            v4("198.51.100.0", 24),   // documentation
            v4("203.0.113.0", 24),    // documentation
            v4("224.0.0.0", 4),       // multicast
            v4("240.0.0.0", 4));      // reserved, includes the broadcast address

    private static final List<Prefix> IPV6 = List.of(
            v6("::", 96),             // unspecified, loopback and the deprecated IPv4-compatible addresses
            v6("64:ff9b::", 96),      // NAT64, embeds an IPv4 address
            v6("64:ff9b:1::", 48),    // local-use NAT64, embeds an IPv4 address
            v6("100::", 64),          // discard-only
            v6("2001::", 23),         // IETF protocol assignments, includes Teredo
            v6("2001:db8::", 32),     // documentation
            v6("2002::", 16),         // 6to4, embeds an IPv4 address
            v6("3fff::", 20),         // documentation
            v6("5f00::", 16),         // segment routing SIDs
            v6("fc00::", 7),          // unique local
            v6("fe80::", 10),         // link-local
            v6("fec0::", 10),         // site-local, deprecated
            v6("ff00::", 8));         // multicast

    private SpecialUseAddresses() {
    }

    static boolean isSpecialUse(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            return IPV4.stream().anyMatch(prefix -> prefix.contains(bytes));
        }
        if (address instanceof Inet6Address) {
            return IPV6.stream().anyMatch(prefix -> prefix.contains(bytes));
        }
        return true;
    }
}
