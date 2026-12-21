package io.pikepayment.wallet.account;

import java.util.UUID;

public record User(UUID id, String email, String name) {
}
