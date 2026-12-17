package org.edu_sharing.spring.security.server.oauth2.cimd;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Resolves a host name to its addresses. The fetcher resolves a host exactly once per request and connects to one of the addresses it
 * checked; the resolver is a seam so that this can be tested without a network.
 */
@FunctionalInterface
public interface HostResolver {

    /** The resolver of the system. */
    HostResolver SYSTEM = InetAddress::getAllByName;

    InetAddress[] resolve(String host) throws UnknownHostException;
}
