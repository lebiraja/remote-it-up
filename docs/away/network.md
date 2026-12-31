# Network: the one connection, drops and login pages

## 1. The way to the relay
| Topic | Value |
|---|---|
| Protocol | WebSocket over TLS on TCP 443, like a website. Nothing else is needed |
| Name | A subdomain of Lebi's domain. Not in the repo. The name can become known, so it protects nothing |
| Keeping it open | A tiny message every 60 s, which the relay answers without waking up **[doc]**. Silence for 90 s, or 10 s while in use, means the line is dead |
| New network | The phone changes from Wi-Fi to mobile data: a new call at once. The streams end, the link comes back, files go on where they stopped |
| Trying again | After 1, 2, 4, 8 s and so on up to 60 s, with some chance in it. At once after a network change |
| Cloudflare restarts the relay | Both lines break now and then, for example after an update of the relay **[doc]**. Same handling |
| Delay | Phone to Cloudflare to the relay to the laptop. The relay is asked to run in Asia, but the exact city is not ours to choose **[doc]**. Measured in stage 0 |

**Streams do not survive a new call.** Going on inside the same connection would need numbering and keeping of everything sent. Files have their own resume and the screen opens again, so it is not worth it.

## 2. When the laptop's Wi-Fi drops
Nobody is near the laptop, so it has to help itself. The guardian listens to NetworkManager's signals and does not poll. The carrier tells it when the relay falls silent, because NetworkManager only checks every 300 s **[source 4]**.

```text
      ┌──────────┐ joined  ┌──────────┐ has internet ┌──────────┐   relay answers ┌────────┐
 ────►│ No Wi-Fi ├────────►│ Joined   ├─────────────►│ Internet ├───────────────►│ Online │
      └────▲─────┘         └────┬─────┘              └────▲─────┘                └───┬────┘
           │                    │ login page              │ signed in                │
           │                    ▼                         │                          │
           │               ┌────────────┐─────────────────┘                          │
           │               │ Login page │                                            │
           │               └────────────┘                                            │
           └──────────────────────── silence for 5 s in use, 60 s idle ──────────────┘
```

| Step | After | The guardian does |
|---|---|---|
| 0 | Always first | Does the internet work and only the relay is silent? Then the Wi-Fi is left alone and the carrier keeps trying |
| 1 | 0 s | Asks NetworkManager to check the internet now |
| 2 | Login page seen | Signs in (section 4) |
| 3 | Wi-Fi gone | "Connect" for the saved network after 5, 10, 20, 40 s, then every 60 s, for ever |
| 4 | 3 minutes, network visible | Switches Wi-Fi off and on |
| 5 | 10 minutes, network visible | Restarts NetworkManager, then reloads the Wi-Fi driver. Once an hour at most |
| 6 | 10 minutes, network not visible | Waits. Tries other networks only if Lebi listed them |
| 7 | Always | Writes each step to a small local log. The phone shows it after the return |

**It never restarts the laptop by itself.** After a restart it waits at the login, which is worse than being offline.

What makes step 3 necessary, although NetworkManager reconnects by itself: with company-style Wi-Fi (802.1X) it can give up after 3 failed sign-ins and stay blocked **without a time limit**, even with a saved password **[source 3]**. So the setup also sets both retry limits of that network to "for ever".
Exception: if the Wi-Fi **rejects** the password (not a timeout), try 3 times, then once every 6 hours. More could lock the account, stopping for ever could strand the laptop. A newly typed password starts it again at once.

### What survives
| Outage | Connection | Screen | Laptop | File |
|---|---|---|---|---|
| Up to 60 s | Comes back by itself | Last picture, then goes on | Stays unlocked | Goes on where it stopped |
| 1 to 10 minutes | Comes back by itself while the app's page or a file is active | "Continue" with **one fingerprint** | Has locked itself after 60 s, if this session had unlocked it | Goes on by itself |
| Longer | One tap | One fingerprint | Locked | Goes on after the tap |

Locking after 60 s is on purpose: an open desktop in a lab with nobody controlling it is worse than one more fingerprint.
After the Wi-Fi is back, add the time it needs to join (up to 60 s until the next try) and up to 60 s until the next call.

Today the service drops a silent link after about 35 s and does not come back within 25 s **[lab]**. The fix is a hello as soon as the carrier is back, not another timer.

## 3. Campus Wi-Fi with one account
A typical campus network of this kind:

| Fact | Consequence |
|---|---|
| Company-style sign-in (WPA2-Enterprise, PEAP) | The Wi-Fi password must be stored for the whole system, not only for the logged-in user. The setup checks it |
| Only **one registered device address** per account | The guardian never changes the Wi-Fi address. "Ready to leave" compares the active one with the registered one. A second device on the same account may not get in, so the phone probably uses mobile data |
| A FortiGate-style login page after joining | Section 4 |
| Devices may be kept apart from each other | Does not matter: both call the relay |
| Unknown rules for outgoing traffic | TCP 443 to Cloudflare is what every second website needs. Stage 0 checks it |
| Several campus networks with different rules | Lebi picks one. No automatic hopping |

**Check this before leaving a laptop alone:** does the Wi-Fi profile check the network's certificate? Many campus instructions leave it out. Then a fake access point with the same name could collect the account name and crack the password offline **[source 5]**. The laptop alone in a room would join it by itself. The setup looks at this and warns. The fix is to set the certificate authority and server name in the profile. It has to be tried while sitting at the laptop, because a wrong value locks it out.

## 4. The login page
**How such a page works [sources 1, 2]:** the first plain web request is answered with a login form that contains a hidden one-time value. After name and password it may open a "keepalive" page that must stay open, or the login ends. Timeouts are set by the campus. About one login per day of use has been seen. Whether the login ends when that page closes is **not known** and decides the design.

| Step | Sign-in helper |
|---|---|
| 1 | Starts when NetworkManager says "login page", on exactly the saved network. Setup checks that this test is switched on |
| 2 | Follows the redirect. Goes on only if the address is **exactly the saved host**, over HTTPS, with a valid certificate |
| 3 | Reads the form and fills in name and password |
| 4 | If a keepalive page is offered, a small service stays running and asks for it again at the pace it states, until the network changes |
| 5 | Checks the internet, then the relay |
| 6 | On "wrong password": one more try after 6 hours, then only after a newly typed password. The phone mostly cannot be told, because the laptop is offline |
| 7 | At most 3 tries in 10 minutes, then every 15 minutes |

- The password is typed once into the setup on the laptop. It is stored as a systemd credential, bound to this laptop's security chip, and readable only by this helper. It never goes to the phone, to Cloudflare, the logs or the repo.
- Without disk encryption, someone who steals the whole laptop may still get at it. If it is stolen, change the campus password.
- It signs in with **Lebi's own account only**.
- A captcha or a one-time code cannot be automated. Then the app says "Your laptop needs someone to sign in to the Wi-Fi".
- **Rules:** a campus may forbid automatic sign-in, tunnels or remote access. Lebi checks that. This project does not hide its traffic, pretend to be something else, or get around a block. If both ways are blocked, the app says so.
- If the network opens encrypted connections (inspection), the relay's certificate will not match and the carrier refuses. Lock 2 would hold even then. The campus's certificate is never installed to get around that.

## 5. Staying awake
| Cause | Today | Fix |
|---|---|---|
| GNOME's idle sleep | GNOME can suspend after an hour, also on the charger | Hold off sleep while Away is on: on the charger always, on battery down to 20% |
| The login screen has its own sleep setting | Unknown | Setup checks and sets it too, or a restarted laptop sleeps **[source 6]** |
| Closed lid | Sleeps, and there is no display to show | "Ready to leave" asks to leave it open. The app says why |
| Charger pulled or power cut | Runs on battery | Tells the phone if connected. Sleeps at 20%, after saying goodbye |
| Power returns while it sleeps | Stays asleep | To test: wake by the clock every 30 minutes, stay awake if the charger has power, else sleep again. Without it, a long power cut ends the weekend |
| Asleep | Cannot be woken over Wi-Fi from outside | Only the clock, as above |
| System hangs | Often no watchdog is active | Later: switch it on, with Lebi's yes, because a false alarm restarts the laptop |
