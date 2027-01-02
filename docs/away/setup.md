# Setting up Away with your own Cloudflare account

About 20 minutes. At the end, your phone reaches your laptop from any network, through a relay that only these two can enter.

**All names here are examples.** Put your own in place of `link.example.com`. Never commit your subdomain, certificates or fingerprints to a public repo.

## You need
- A domain that is managed by Cloudflare. The free plan is enough. Switch on two-factor sign-in for the account: it guards the whole domain.
- Node.js on the laptop.
- Laptop package and phone app from this repo, built and paired ([../build.md](../build.md)).
- A phone with a fingerprint reader and a finger added in Android's settings.
- Permission. Some campus and company networks forbid remote access. Read their rules first.

Optional: `tools/away-check` on the network where the laptop will stay. It must reach Cloudflare over port 443, and nothing may open encrypted traffic on the way.

## 1. Choose a subdomain
Take one that no site uses yet, for example `link.example.com`. Do not open or look it up before step 2 is done. Networks remember "does not exist" for up to 30 minutes.

## 2. Deploy the relay
    cd away/relay
    npm ci --ignore-scripts
    npm test
    npx wrangler login
    npx wrangler deploy --domain link.example.com

`login` opens your browser. `deploy` also makes the DNS entry. The relay is closed for now: without its three settings from step 7 it refuses everybody.

## 3. Make the laptop's key
    remote-it-up-away setup link.example.com

This writes `laptop.key` and the signing request `laptop.csr` to `~/.config/remote-it-up/away/`. The key never leaves the laptop.

## 4. Make the phone's key
With phone and laptop near each other:
1. Phone: your laptop → ⋮ → **Away** → **Set up**.
2. Laptop: **Allow** on the notification "Let ... reach this laptop from anywhere?".

The phone makes two keys in its Keystore and sends only a signing request. It is now in `phone.csr`, beside the laptop's.

## 5. Ask for certificates on this subdomain
Cloudflare dashboard → your domain → **SSL/TLS** → **Client Certificates**. Under **Hosts**, press **Edit**, add `link.example.com`, **Save**.

## 6. Sign both requests
On the same page, **Add Certificate**, once for each device:
1. Certificate Authority: **Cloudflare Managed CA**.
2. **Use my private key and CSR**. Do not let Cloudflare make the key.
3. Paste the whole text of `laptop.csr`, the second time `phone.csr`. These files hold no secret.
4. Choose how long it is valid, then **Continue**.
5. Copy the certificate to a file, such as `~/laptop.pem` and `~/phone.pem`. It looks like this:

       -----BEGIN CERTIFICATE-----
       MIID...example...
       -----END CERTIFICATE-----

Then give both to the laptop. It refuses a certificate that does not belong to its key:

    remote-it-up-away import ~/laptop.pem ~/phone.pem

The phone fetches its own from the laptop when it is near.

## 7. Block everybody else
Dashboard → **Security** → **Security rules** → **Create rule** → **Custom rules** → **Edit expression**:

    (http.host eq "link.example.com" and (not cf.tls_client_auth.cert_verified or cf.tls_client_auth.cert_revoked))

Action **Block**, then **Deploy**.

- **Keep the `http.host` part.** Without it the rule closes every other site on your domain.
- **Keep the `cert_revoked` part.** Cloudflare still calls a revoked certificate verified.

## 8. Open the relay for these two
In `away/relay`. This needs `jq`:

    remote-it-up-away fingerprints \
      | jq -Rn '[inputs | split(" ") | {(.[0]): .[1]}] | add + {ENABLED: "yes"}' \
      | npx wrangler secret bulk

| Setting | Example |
|---|---|
| `PHONE_CERT` | `3f9a...64 hex characters...c21b`, SHA-256 of the phone's certificate |
| `LAPTOP_CERT` | The same for the laptop |
| `ENABLED` | `yes`. Anything else closes the relay for both |

## 9. Try the door
    D=~/.config/remote-it-up/away
    curl -s -o /dev/null -w '%{http_code}\n' https://link.example.com/v1
    curl -s -o /dev/null -w '%{http_code}\n' --cert $D/laptop.pem --key $D/laptop.key https://link.example.com/v1

| Who | Right answer |
|---|---|
| Without a certificate | `403` |
| The laptop | `426`: let in, but curl does not speak the relay's language |

If the laptop gets `403`: an answer with a page comes from the rule of step 7, an empty one from the relay and its settings of step 8.

## 10. Switch on and try it
    gdbus call --session -d org.kde.kdeconnect -o /modules/kdeconnect/away -m org.kde.kdeconnect.away.setEnabled true

1. Near the laptop, open the **Away** page on the phone once, so that it fetches its certificate.
2. Laptop on a Wi-Fi that is not your phone's hotspot. Phone: Wi-Fi, hotspot and Bluetooth off, mobile data on.
3. **Away** → **Connect** → fingerprint.
4. Open **Screen**. The very first time, the laptop asks for "Allow".
5. **Hang up**, then connect again. It must ask for your finger.

Everyday use: [guide.md](guide.md).

## Another phone or laptop
- **New phone:** pair it, then steps 4, 6, 8 for the phone. Revoke the old certificate.
- **New laptop:** steps 3 to 6 and 8. Revoke the old certificates.
- `import` always wants both files. Certificates that stay are in `~/.config/remote-it-up/away/`.

## Close or remove it
- **Close at once, keep everything:** `echo no | npx wrangler secret put ENABLED` in `away/relay`.
- **Remove:**
  1. Switch Away off on the laptop.
  2. `npx wrangler delete` in `away/relay`.
  3. Dashboard: revoke both certificates, take the subdomain off the **Hosts** list, delete the rule.
  4. Unpair phone and laptop, which deletes the phone's Away keys. Then delete `~/.config/remote-it-up/away/` and pair again.

## Optional: the guardian
A system service that brings the laptop's Wi-Fi back while Away is on. Tested with stand-ins only, never yet on a real Wi-Fi, so it is not switched on by itself:

    sudo systemctl enable --now remote-it-up-guardian
