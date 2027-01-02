# First setup

Lebi signs in to Cloudflare by hand. No password, token or private key goes through chat, the repo or a log.

## Before anything
| # | Who | Step | Check |
|---|---|---|---|
| 1 | Lebi | Read the campus rules on remote access, VPNs and automatic sign-in | Allowed, or stop |
| 2 | Lebi | On the campus Wi-Fi: run `tools/away-check` | TCP 443 is open and nothing opens encrypted traffic, or stop |

## The relay
| # | Who | Step | Check |
|---|---|---|---|
| 3 | Lebi | Choose a subdomain that no other site uses | The name has no DNS entry yet |
| 4 | Lebi | `npx wrangler login` in `away/relay/`, in the browser | |
| 5 | *Tool* | Makes the laptop's key and signing request. The phone makes its own in its Keystore | No key leaves its device |
| 6 | Lebi | Dashboard, SSL/TLS, Client Certificates: sign both requests, and add the subdomain to the list of names that ask for a certificate | Two certificates |
| 7 | Lebi | Dashboard, Security rules: on this subdomain, block every request without a verified certificate, **and with a revoked one**: Cloudflare still calls those verified. `(http.host eq "<subdomain>" and (not cf.tls_client_auth.cert_verified or cf.tls_client_auth.cert_revoked))` | **Only this subdomain** in the rule, or the other sites close too |
| 8 | *Tool* | Puts the two fingerprints into the relay's secret settings and deploys it | |
| 9 | *Tool* | Tries the door: without a certificate, and with a foreign one. Then with each device | First two refused, last two let in |

## Both devices, on the desk, Bluetooth on (stages 2 and 3)
| Who | Step |
|---|---|
| Lebi | Phone: switch on Away, fingerprint. Laptop: "Allow". Same number on both |
| *Tool* | Checks sleep settings, Wi-Fi retry limits and internet check. Each with a tick or a sentence |
| Lebi | Allow the laptop screen once, choose the folders for files |
| Lebi | Optional: type the login page's password on the laptop, one test sign-in |
| Lebi | Optional: the Wi-Fi's certificate and server name. The tool tries it and **goes back by itself** after 60 s if it fails |
| Lebi | Rehearsal: phone on mobile data, laptop in sight. Connect, unlock, screen, one file each way. Then switch the laptop's Wi-Fi off and on: it must come back by itself |

## Every time before leaving
One button, "Ready to leave": charging, lid open, right Wi-Fi, registered address, not on this phone's hotspot, laptop in its seat at the relay, no restart waiting, Away on. Green, or one sentence on what to do.

## Undo
- "Remove Away" on both devices takes back keys and every changed setting.
- `npx wrangler delete` in `away/relay/` removes the relay and its subdomain. Then revoke both certificates and remove the rule.
