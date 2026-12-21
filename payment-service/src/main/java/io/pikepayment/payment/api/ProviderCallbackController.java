package io.pikepayment.payment.api;

import io.pikepayment.payment.Operations;
import io.pikepayment.payment.PaymentProperties;
import io.pikepayment.payment.provider.HttpProvider;
import io.pikepayment.payment.security.Hashes;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Late or repeated results from the provider. They take the same path as every other outcome. */
@RestController
public class ProviderCallbackController {

    private final Operations operations;
    private final JsonMapper json;
    private final String secret;

    public ProviderCallbackController(Operations operations, JsonMapper json, PaymentProperties properties) {
        this.operations = operations;
        this.json = json;
        this.secret = properties.provider().callbackSecret();
    }

    @PostMapping("/provider/callbacks")
    public ResponseEntity<Void> result(@RequestHeader("X-Provider-Signature") String signature, @RequestBody String body) {
        if (!Hashes.equal(Hashes.hmacSha256(secret, body), signature)) {
            return ResponseEntity.status(401).build();
        }
        HttpProvider.Result result = json.readValue(body, HttpProvider.Result.class);
        operations.settle(result.operationRef(), result.toOutcome());
        return ResponseEntity.noContent().build();
    }
}
