# First setup

Steps 1 to 4 decide whether the rest is worth it. Lebi signs in to Cloudflare by hand; no password or code goes through a script.

## Try it first, without any new code (stage 0)
| # | Who | Step | Check |
|---|---|---|---|
| 1 | Lebi | Read the campus rules on VPNs, remote access and automatic sign-in | Allowed, or stop |
| 2 | Lebi | On the campus Wi-Fi: run `tools/away-check` | UDP 443 or TCP 443 reaches Cloudflare, or stop |
| 3 | Lebi | In the Cloudflare dashboard: create a Zero Trust organisation (free plan), start the Mesh wizard, allow only the own e-mail address to add devices, set up two-factor sign-in | The wizard shows both devices as "Connected" at the end |
| 4 | Lebi | Laptop: install `cloudflare-warp-bin`, start its service, join. Phone: install "Cloudflare One Agent", join | Each can ping the other's Mesh address |
| 5 | Together | Split tunnel "Include" with only the Mesh range and the team's sign-in address | A normal website still sees the normal address |
| 6 | Together | Three rules in Cloudflare: phone to laptop, laptop to phone, both on our ports only, then block the rest | A port outside the list is refused, and the log shows it |
| 7 | Together | Laptop firewall: only the phone's Mesh address, only our ports, only on that interface | Same |
| 8 | Lebi | Phone on mobile data: add the laptop's Mesh address in the app under "Add devices by IP" | They link |

**Until stage 2 is built, a link over the Mesh has the same rights as one at home.** So for the trial it is switched on only while testing, with Lebi at the laptop.

## Later, done by our own setup (stages 2 and 3)
| Who | Step |
|---|---|
| *Tool* | Finds the Mesh interface and address, checks the firewall, sleep settings, Wi-Fi retry limits and internet check. Each with a tick or a sentence |
| Lebi | Phone: switch on Away, fingerprint. Laptop: "Allow". Same number on both |
| Lebi | Allow the laptop screen once, choose the folders for files |
| Lebi | Optional: type the login page's password on the laptop, one test sign-in |
| Lebi | Optional: the Wi-Fi's certificate and server name. The tool tries it and **goes back by itself** after 60 s if it fails |
| Lebi | Rehearsal: phone on mobile data, laptop in sight. Connect, unlock, screen, one file each way. Then switch the laptop's Wi-Fi off and on: it must come back by itself |

## Every time before leaving
One button, "Ready to leave": charging, lid open, right Wi-Fi, registered address, not on this phone's hotspot, Mesh connected on both, no restart waiting, Away on. Green, or one sentence on what to do.

## Undo
- Laptop: `sudo systemctl disable --now warp-svc`, remove the package and the firewall rules. "Remove Away" takes back everything our setup changed.
- Phone: remove the Cloudflare app.
- Cloudflare: remove both devices from the account.
