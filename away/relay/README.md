# Relay

Joins the phone and the laptop when they are on different networks. Runs on Cloudflare Workers with one Durable Object. Design: [docs/away/architecture.md](../../docs/away/architecture.md).

    npm ci --ignore-scripts
    npm run check     types
    npm test          builds it and runs it in Cloudflare's local engine

Deploying, the certificates and the rule in the dashboard: [docs/away/setup.md](../../docs/away/setup.md).

| Setting (secret) | Value |
|---|---|
| `PHONE_CERT`, `LAPTOP_CERT` | SHA-256 fingerprints of the two client certificates |
| `ENABLED` | `yes`. Anything else closes the relay |

Without all three nobody gets in. The subdomain and the fingerprints never go in the repo.
