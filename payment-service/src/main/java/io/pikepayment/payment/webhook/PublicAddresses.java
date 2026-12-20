package io.pikepayment.payment.webhook;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;

/**
 * Keeps webhooks out of our own network (SSRF protection). A merchant chooses the address, so without this check it
 * could make us call the database, the cloud metadata service or an internal admin page.
 *
 * <p>The check is part of name resolution, and the connection uses exactly the addresses that passed. Checking the name
 * earlier and resolving it again for the connection would leave a gap for DNS rebinding.
 */
public class PublicAddresses implements DnsResolver {

    private final DnsResolver dns;
    private final Set<String> trustedHosts;
    private final boolean httpAllowed;

    /** @param trustedHosts names that may be internal; for local development and tests only */
    public PublicAddresses(Set<String> trustedHosts, boolean httpAllowed) {
        this(SystemDefaultDnsResolver.INSTANCE, trustedHosts, httpAllowed);
    }

    PublicAddresses(DnsResolver dns, Set<String> trustedHosts, boolean httpAllowed) {
        this.dns = dns;
        this.trustedHosts = trustedHosts;
        this.httpAllowed = httpAllowed;
    }

    /** Early feedback when a merchant registers an address. The real protection is {@link #resolve}. */
    public void requireValid(String url) {
        URI uri = URI.create(url);
        boolean scheme = "https".equalsIgnoreCase(uri.getScheme()) || httpAllowed && "http".equalsIgnoreCase(uri.getScheme());
        if (!scheme || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("webhookUrl must be an https address without credentials");
        }
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = dns.resolve(host);
        if (trustedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            return addresses;
        }
        // One internal address is enough to refuse: the client would be free to choose it.
        for (InetAddress address : addresses) {
            if (!isPublic(address)) {
                throw new UnknownHostException(host + " does not resolve to a public address");
            }
        }
        return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        return dns.resolveCanonicalHostname(host);
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        if (a instanceof Inet4Address) {
            return !(first == 0 || first >= 240                               // "this network", reserved, broadcast
                    || first == 100 && second >= 64 && second <= 127          // carrier-grade NAT
                    || first == 192 && second == 0 && b[2] == 0               // protocol assignments
                    || first == 198 && (second == 18 || second == 19));       // benchmarking
        }
        // IPv6: only global unicast (2000::/3), without the ranges that can wrap an IPv4 address.
        boolean globalUnicast = (first & 0xe0) == 0x20;
        boolean sixToFour = first == 0x20 && second == 0x02;
        boolean teredo = first == 0x20 && second == 0x01 && b[2] == 0 && b[3] == 0;
        return globalUnicast && !sixToFour && !teredo;
    }
}
