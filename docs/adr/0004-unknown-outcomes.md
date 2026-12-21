# ADR 0004: "Unknown" is a state, and only asking resolves it

**Status:** accepted

## Context
A request was sent to the provider and no answer came back. The customer may or may not have been charged. Failing the payment loses money; sending the request again may charge twice.

## Decision
1. **Write first, then call.** A `provider_operation` row is committed as `IN_FLIGHT` before the request leaves. A crash therefore looks exactly like a timeout.
2. **Ask, do not repeat.** Recovery queries the provider with the same operation id.
3. **"Not found" is not "no".** The request may still be on its way. Each request carries `validUntil`; the provider promises not to process it later. Only "not found" that was asked after `validUntil` plus a clock margin is final.
4. **After a final "never processed":** an authorization fails and is never sent again. A capture or void is sent again as a new operation, at most three times.
5. **Every outcome takes one path.** Direct answer, recovery and callback all call `settle`, under a lock on the payment. The first definite outcome wins.
6. **No safe option left** means `MANUAL_REVIEW`, not a guess.

## What this depends on
The guarantee needs two things from the provider: a status query, and respect for `validUntil`. Without a status query no system can rule out a double charge. The simulator does **not** deduplicate requests, so a mistake on our side shows up as a real second charge.

## Consequences
A payment can stay unknown for as long as the provider is unreachable. That is honest: the API answers `202` and says so.
