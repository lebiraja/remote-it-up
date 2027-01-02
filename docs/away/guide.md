# Using Away

For everyday use. First setup: [setup.md](setup.md). How it is secured: [security.md](security.md).

## What "Connect" is
Near each other, phone and laptop talk directly and you need none of this. On different networks they cannot find each other, so both call a meeting point: a small relay on your own subdomain at Cloudflare.

```
 Phone  ------->  link.example.com  <-------  Laptop
(mobile data)     (relay at Cloudflare)      (any Wi-Fi)
```

1. While Away is on, the laptop keeps one quiet line to the relay open.
2. You press **Connect** on the phone, and it calls the same relay.
3. Cloudflare and the relay let in only these two devices, by their certificates.
4. Phone and laptop check each other's pairing certificate and seal the line with TLS 1.3 of their own. Cloudflare passes on bytes that it cannot read.
5. You give your fingerprint. The phone signs a number that the laptop has just made up. Until the laptop has checked it, it refuses everything else.
6. It is open.

The laptop's password is never asked for and never sent.

## Before you leave
1. Put the laptop on the charger, lid open, **on a Wi-Fi that stays there**. Not on your phone's hotspot: it leaves with you.
2. In the app: your laptop → ⋮ → **Away** → **Check before leaving**. Each line is fine or says what to do.

## Connect
1. Your laptop → ⋮ → **Away** → **Connect**, or **Connect through the internet** on the page of a laptop that is out of reach.
2. Fingerprint.
3. Use the laptop as usual.

| Works | Does not work from away |
|---|---|
| The laptop's screen, touch and typing | Approving `sudo` |
| Files from the phone to the laptop | Sleep, restart, shut down |
| Files from the laptop to the phone, on the page with its folders | Saved commands, opening links on the laptop |
| Unlocking and locking the laptop | Clipboard from laptop to phone |
| Touchpad, keyboard, media, the laptop's notifications | Pairing and setting up Away |

A button that does not work from away says "This works only near the laptop." All rules: [features.md](features.md).

## When it ends
| What happens | Result |
|---|---|
| You press **Hang up** | Closed at once. The next call needs a finger |
| The line breaks | It returns by itself within 60 s, without a finger. After that you need one |
| You change between Wi-Fi and mobile data | The same |
| The app is closed or killed | The next call needs a finger |
| Nothing is used for 10 minutes, or 4 hours have passed | It ends |
| Phone and laptop are near again | It ends, and the direct link takes over |

If the laptop was unlocked during the call, it is locked again at the end.

## The laptop's screen on mobile data
Scrolling and video cost much: on a good line 1 to 2 MB a second. The bar shows what this visit has used.

- **Save data** (the gauge in the bar) keeps it to about 50 kB a second. Good for reading and typing, slow for anything that moves.
- On a slow line you see fewer pictures, but the newest. The phone does that by itself and says so once.

## On and off
On the laptop: the **Away** button on the desktop panel, on and off. It is there once Away is set up. While Away is on, there is also a sign in GNOME's top bar, with **Switch Away off** in its menu.

Without the GNOME extension:

    gdbus call --session -d org.kde.kdeconnect -o /modules/kdeconnect/away -m org.kde.kdeconnect.away.setEnabled true

With `false` at the end it switches off. Away stays as it is across restarts, but somebody has to log in to the laptop first.

## When something fails
| The phone says | Cause | Do this |
|---|---|---|
| This phone has no internet | No data, or the relay's name cannot be found | Open any website. If that works, see "New name" below |
| Cloudflare does not answer | The network blocks it, or Cloudflare is down | Try another network |
| Laptop does not answer | It is asleep, switched off, without Wi-Fi, or nobody has logged in since the restart | Nothing can wake it from away |
| Away is switched off on the laptop | | Only at the laptop |
| This phone is no longer allowed in | Its certificate was revoked or replaced, or the relay is closed | [setup.md](setup.md), step 6 |
| This phone's Away key was lost | A new finger was added to the phone. Android then deletes the key | Near the laptop: **Set up** again |
| Another device answered | Somebody is in between, or the pairing changed | Do not use it. Pair again near the laptop |
| Cloudflare daily limit reached | The free plan's daily limit | It is back at 00:00 UTC |

**New name.** In the first half hour after making the subdomain, some networks still say that it does not exist. They remember the answer to an earlier question for up to 30 minutes. Wait, or choose another DNS server.

**What the laptop knows:**

    journalctl --user -u remote-it-up-away -n 20
    gdbus call --session -d org.kde.kdeconnect -o /modules/kdeconnect/away -m org.freedesktop.DBus.Properties.Get org.kde.kdeconnect.away state

`waiting` means that everything is fine and the phone may call. `refused` means that the relay does not accept the laptop's certificate. `offline` means no line to the relay: it tries again by itself, at most a minute apart. `systemctl --user restart remote-it-up-away` makes it try at once.

## If you lose the phone
1. In the Cloudflare dashboard, on any device: **SSL/TLS → Client Certificates**, revoke `remote-it-up phone`.
2. On the laptop: switch Away off, and unpair the phone.

Whoever has the phone still needs your finger to open the laptop from away.
