# Away: every feature from another network

**Status: a design, with stage 1 as the first code.** Lebi chose Cloudflare Mesh for the connection on 31 December 2026. Tested so far: nothing over Cloudflare. It replaces the older plan `docs/remote-access.md`.

## In short
- Phone and laptop join Lebi's own **Cloudflare Mesh**, a private network that is free for this size. Each gets a fixed private address.
- Remote It Up runs over it as over a Wi-Fi. Its own encryption stays, so Cloudflare passes on data it cannot read.
- A **guardian** on the laptop brings it back after lost Wi-Fi, a network login page or a hung service.
- Far away means stricter rules. `sudo` approval never works from away.

## The documents
| File | Answers |
|---|---|
| [architecture.md](architecture.md) | What exists now, what is added, why Cloudflare |
| [network.md](network.md) | Ports, drops, campus Wi-Fi, login pages, sleep |
| [features.md](features.md) | What each feature does from away, and the new features |
| [security.md](security.md) | Who may do what, what Cloudflare sees, theft |
| [failures.md](failures.md) | What can go wrong, what repairs itself, what the app says |
| [setup.md](setup.md) | Every step of the first setup, and who does it |
| [roadmap.md](roadmap.md) | Stages, tests, decisions, open questions |

## Will it work when ...?
"Yes" means designed for it. Nothing here has run on a real campus yet.

| Situation | Answer | Depends on |
|---|---|---|
| Laptop in the hostel room on campus Wi-Fi and charger, phone in class | **Yes** | Campus lets UDP 443 or TCP 443 out to Cloudflare |
| Laptop in the lab, phone elsewhere on the same campus | **Yes**, by way of Cloudflare | Same |
| A lab computer that the laptop can reach | **Yes, through the laptop's screen**. The Mesh itself never opens the lab network | Lab rules |
| File from laptop to phone while the laptop is in the hostel | **Yes, new.** Today it must be started on the laptop. A "Laptop files" page on the phone fixes that | Stage 4 |
| File from phone to laptop | **Yes**, with resume after a break | Stage 4 |
| Laptop's Wi-Fi drops for a while | **Comes back by itself.** After more than a minute the laptop has locked itself: one fingerprint and you go on | The Wi-Fi itself returns |
| The network's login page appears | **Signs in again by itself**, if Lebi allows it and the rules do. If the password changed or a captcha appears, someone has to go there | Stage 3 |
| Laptop's screen is locked | **Yes.** One fingerprint unlocks it and opens the connection | Stage 2 |
| Phone forgotten at home, laptop with Lebi | **Only if switched on before leaving** | Stage 6 |
| Power cut in the hostel | **Until the battery is at 20%**, and only if the Wi-Fi has power too. Then it sleeps | |
| Laptop asleep, shut down, or restarted and nobody logged in | **No.** If the laptop could still say goodbye, the app knows why. Otherwise it shows when it was last seen | Nothing safe fixes this |
| Campus or Cloudflare offline | No, until it returns. Then by itself | |

Marks in these files: **[doc]** Cloudflare's own documentation, **[code]** read in this repo, **[lab]** measured in a simulated network, **[source n]** linked in [roadmap.md](roadmap.md), **[guess]** not proven.
