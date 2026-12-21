package io.pikepayment.payment.ledger;

import io.pikepayment.payment.PaymentProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelFactory;

@Configuration
class LedgerConfiguration {

    /** The factory adds tracing and closes the channel on shutdown. The connection is opened by the first call. */
    @Bean
    LedgerClient ledgerClient(GrpcChannelFactory channels, PaymentProperties properties) {
        return new GrpcLedgerClient(channels.createChannel(properties.ledger().target()), properties.ledger().deadline());
    }
}
