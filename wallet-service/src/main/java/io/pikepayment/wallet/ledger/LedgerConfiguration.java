package io.pikepayment.wallet.ledger;

import io.pikepayment.wallet.WalletProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.ChannelBuilderOptions;
import org.springframework.grpc.client.GrpcChannelFactory;

@Configuration
class LedgerConfiguration {

    @Bean
    LedgerClient ledgerClient(GrpcChannelFactory channels, WalletProperties properties) {
        ChannelBuilderOptions options = ChannelBuilderOptions.defaults()
                .withCustomizer((target, channel) -> channel.defaultLoadBalancingPolicy("round_robin"));
        return new GrpcLedgerClient(channels.createChannel(properties.ledger().target(), options), properties.ledger().deadline());
    }
}
