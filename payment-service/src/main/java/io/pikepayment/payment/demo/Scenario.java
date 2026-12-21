package io.pikepayment.payment.demo;

/** What can go wrong in a demo payment. The card token asks the simulator for exactly one fault. */
public enum Scenario {
    NORMAL("tok_demo_card", "Nothing goes wrong."),
    AUTHORIZE_LOST_RESPONSE("tok_authorize_lost_response", "The provider approves, but its answer is lost on the way back."),
    AUTHORIZE_LOST_REQUEST("tok_authorize_lost_request", "The request never reaches the provider."),
    AUTHORIZE_LATE_PROCESSING("tok_authorize_late_processing", "The provider does not answer now and does the work a few seconds later."),
    AUTHORIZE_DECLINE("tok_authorize_decline", "The provider says no."),
    CAPTURE_LOST_RESPONSE("tok_capture_lost_response", "The capture is done, but its answer is lost."),
    CAPTURE_DUPLICATE_RESPONSE("tok_capture_duplicate_response", "The provider answers the capture twice."),
    CAPTURE_DECLINE("tok_capture_decline", "The money is held, then the provider refuses to take it.");

    private final String cardToken;
    private final String description;

    Scenario(String cardToken, String description) {
        this.cardToken = cardToken;
        this.description = description;
    }

    public String cardToken() {
        return cardToken;
    }

    public String description() {
        return description;
    }
}
