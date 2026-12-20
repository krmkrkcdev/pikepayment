# ADR 0013: Rolling updates without lost requests

**Status:** accepted; **not yet verified on a cluster**

## Decision
| Problem | Answer |
|---|---|
| A new pod gets requests before it can serve them | readiness probe, `maxUnavailable: 0` |
| An old pod still gets requests after it was told to stop, because endpoints are updated in parallel | `preStop` pause of 8 seconds before SIGTERM |
| Requests and messages in progress are cut off | graceful shutdown of 20 seconds, grace period of 40 |
| Work is cut off anyway | nothing special: it is a crash, and crashes are handled (ADR 0004, 0008) |
| gRPC keeps one long connection to one pod | headless service, round robin in the client |
| A node is drained | pod disruption budget |

**Migrations** run in an init container as the owner of the tables. The service itself runs without that password and has no right to change tables. During an update, the old version works on the new schema, so a migration may only add things. Renaming takes two releases.

**Network policy.** The payment service calls addresses that merchants choose. Besides the check in the code (ADR 0010), the network lets it reach only its own namespace, DNS, and public addresses on port 443.

Helm holds the three services only. PostgreSQL and RabbitMQ in `deploy/kind` are for a local cluster; a real installation should use managed ones.

## Consequences
`deploy/kind/rolling-update.sh` replaces all pods under load and fails if one request fails. Its result belongs here once it has been run.
