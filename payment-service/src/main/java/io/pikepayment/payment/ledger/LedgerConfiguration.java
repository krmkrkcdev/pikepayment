package io.pikepayment.payment.ledger;

import io.pikepayment.payment.PaymentProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.ChannelBuilderOptions;
import org.springframework.grpc.client.GrpcChannelFactory;

@Configuration
class LedgerConfiguration {

    /** The factory adds tracing and closes the channel on shutdown. The connection is opened by the first call. */
    @Bean
    LedgerClient ledgerClient(GrpcChannelFactory channels, PaymentProperties properties) {
        // One HTTP/2 connection carries all calls and would stay with a single ledger instance. With a target such as
        // dns:///ledger-service:9090 the client knows every instance and takes turns.
        ChannelBuilderOptions options = ChannelBuilderOptions.defaults()
                .withCustomizer((target, channel) -> channel.defaultLoadBalancingPolicy("round_robin"));
        return new GrpcLedgerClient(channels.createChannel(properties.ledger().target(), options), properties.ledger().deadline());
    }
}
