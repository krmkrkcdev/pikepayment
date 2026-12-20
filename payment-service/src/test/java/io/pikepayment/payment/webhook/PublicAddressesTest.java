package io.pikepayment.payment.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Set;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PublicAddressesTest {

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.169.254", "0.0.0.0",
            "0.1.2.3", "100.64.0.1", "100.127.255.255", "192.0.0.1", "198.18.0.1", "198.19.255.255", "224.0.0.1", "240.0.0.1", "255.255.255.255",
            "::", "::1", "fe80::1", "fc00::1", "fd00:ec2::254", "ff02::1", "::ffff:10.0.0.1", "64:ff9b::a00:1", "2002:a00:1::", "2001:0:1::"})
    void internalAddressesAreNotPublic(String address) throws UnknownHostException {
        assertThat(PublicAddresses.isPublic(InetAddress.getByName(address))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "172.15.0.1", "172.32.0.1", "100.63.0.1", "100.128.0.1", "198.17.0.1", "198.20.0.1", "192.0.1.1", "223.255.255.255", "2606:4700::1", "2001:4860::1"})
    void theRestOfTheInternetIs(String address) throws UnknownHostException {
        assertThat(PublicAddresses.isPublic(InetAddress.getByName(address))).isTrue();
    }

    @Test
    void oneInternalAddressAmongPublicOnesIsEnoughToRefuse() {
        PublicAddresses guard = new PublicAddresses(answering("8.8.8.8", "10.0.0.1"), Set.of(), false);
        assertThatThrownBy(() -> guard.resolve("shop.example")).isInstanceOf(UnknownHostException.class);
    }

    /** DNS rebinding: the name is public when it is checked and internal a moment later. */
    @Test
    void aNameIsCheckedEveryTimeItIsResolved() throws UnknownHostException {
        String[] current = {"8.8.8.8"};
        PublicAddresses guard = new PublicAddresses(new Fixed() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return new InetAddress[] {InetAddress.getByName(current[0])};
            }
        }, Set.of(), false);
        assertThat(guard.resolve("shop.example")).hasSize(1);
        current[0] = "169.254.169.254";
        assertThatThrownBy(() -> guard.resolve("shop.example")).isInstanceOf(UnknownHostException.class);
    }

    /** Some resolvers read a plain number as an address. Registration refuses it, but this is the check that counts. */
    @Test
    void aNumberThatMeansLocalhostIsRefused() {
        assertThatThrownBy(() -> new PublicAddresses(Set.of(), false).resolve("2130706433")).isInstanceOf(UnknownHostException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://shop.example/", "ftp://shop.example/", "https://user:pw@shop.example/", "https:///path", "file:///etc/passwd", "shop.example"})
    void onlyPlainHttpsAddressesCanBeRegistered(String url) {
        PublicAddresses guard = new PublicAddresses(Set.of(), false);
        assertThatThrownBy(() -> guard.requireValid(url)).isInstanceOf(IllegalArgumentException.class);
        guard.requireValid("https://shop.example/hook");
    }

    private static DnsResolver answering(String... addresses) {
        return new Fixed() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] result = new InetAddress[addresses.length];
                for (int i = 0; i < addresses.length; i++) {
                    result[i] = InetAddress.getByName(addresses[i]);
                }
                return result;
            }
        };
    }

    private abstract static class Fixed implements DnsResolver {
        @Override
        public String resolveCanonicalHostname(String host) {
            return host;
        }
    }
}
