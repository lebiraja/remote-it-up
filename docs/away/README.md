# Away: every feature from another network

**Status: works, first version.** Used on 2 January 2027 with a real phone on mobile data, a laptop on another network, and the relay at Cloudflare. Not yet on a campus network. Picture steps for a slow line, the phone left behind and the sign-in to network login pages are not built: [roadmap.md](roadmap.md).

**To use it, start with [guide.md](guide.md). To set it up with your own Cloudflare account, [setup.md](setup.md).** The other files are the design. Where they differ from the first version, the top of [features.md](features.md) and [protocol.md](protocol.md) count.

## In short
- Phone and laptop both call a **relay**: a small program on a subdomain in your own Cloudflare account. It joins the two calls. No second app, no VPN, no rented server.
- Only two devices get in. Each has a certificate for a private key of its own.
- Everything inside is sealed between phone and laptop. The relay passes on data it cannot read.
- A **guardian** on the laptop brings it back after lost Wi-Fi, a network login page or a hung service.
- Far away means stricter rules. `sudo` approval never works from away.

## The documents
| File | Answers |
|---|---|
| [guide.md](guide.md) | What Connect does, everyday use, what to do when it fails |
| [setup.md](setup.md) | Cloudflare and both devices, step by step, with examples |
| [architecture.md](architecture.md) | What exists now, what is added, why Cloudflare |
| [network.md](network.md) | The one connection, drops, campus Wi-Fi, login pages, sleep |
| [features.md](features.md) | What each feature does from away, and the new features |
| [security.md](security.md) | Who may do what, what Cloudflare sees, theft |
| [failures.md](failures.md) | What can go wrong, what repairs itself, what the app says |
| [protocol.md](protocol.md) | What the parts say to each other |
| [roadmap.md](roadmap.md) | Stages, tests, decisions, open questions |

## Will it work when ...?
"Yes" means designed for it. Nothing here has run on a real campus yet, and rows with a stage above 2 are not all built.

| Situation | Answer | Depends on |
|---|---|---|
| Laptop in the hostel room on campus Wi-Fi and charger, phone in class | **Yes** | Campus lets TCP 443 out to Cloudflare, like any website |
| Laptop in the lab, phone elsewhere on the same campus | **Yes**, by way of Cloudflare | Same |
| A lab computer that the laptop can reach | **Yes, through the laptop's screen**. The relay itself never opens the lab network | Lab rules |
| File from laptop to phone while the laptop is in the hostel | **Yes.** Pick it on the page with the laptop\'s folders. It goes on after a break | |
| File from phone to laptop | **Yes.** After a break it has to be sent again: going on is not built yet | |
| Laptop's Wi-Fi drops for a while | **Comes back by itself.** After more than a minute the laptop has locked itself: one fingerprint and you go on | The Wi-Fi itself returns |
| The network's login page appears | **Signs in again by itself**, if Lebi allows it and the rules do. If the password changed or a captcha appears, someone has to go there | Stage 3 |
| Laptop's screen is locked | **Yes.** One fingerprint unlocks it and opens the connection | Stage 2 |
| Phone forgotten at home, laptop with Lebi | **Only if switched on before leaving** | Stage 6 |
| Power cut in the hostel | **Until the battery is at 20%**, and only if the Wi-Fi has power too. Then it sleeps | |
| Laptop asleep, shut down, or restarted and nobody logged in | **No.** If the laptop could still say goodbye, the app knows why. Otherwise it shows when it was last seen | Nothing safe fixes this |
| Campus or Cloudflare offline | No, until it returns. Then by itself | |

Marks in these files: **[doc]** Cloudflare's own documentation, **[code]** read in this repo, **[lab]** measured in a simulated network, **[source n]** linked in [roadmap.md](roadmap.md), **[guess]** not proven.
