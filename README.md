# Gn0me Home

The companion plugin for the **Gn0me Home** Old School RuneScape clan and its website,
[gn0mehome.com](https://www.gn0mehome.com).

## What it does

A **Gn0me Home** panel in RuneLite's sidebar shows:

- **Upcoming events** for the next week, with one-click **check-in** (including events that
  need a code word) and an undo if you checked in by mistake.
- **Announcements** from the clan, and a tray notification when a new one is posted.
- **Skill/Boss of the Week** standings, with your own placement.
- **Your clan points** and any **prizes you're still owed**.
- **Staff tools**, only for ranks the site allows: the unpaid-payouts list (mark a prize
  paid, with an optional screenshot as proof), the admin backlog, and a step-by-step guide
  that highlights each field while you create a clan event in the in-game Clan Events
  interface. The guide only highlights. It never clicks or types for you.

It also earns you **clan points** automatically for your own level-ups, quest completions,
boss kill-count milestones (every 50 kills), clue scroll completions and pets.

You can turn off each kind of tray notification in the plugin's settings. Turning a
notification off never costs you points.

## Linking your account

You need a Gn0me Home site account (sign in with Discord). For points and check-ins, your
RSN must also be verified on the site.

1. Enable the plugin and open the **Gn0me Home** panel in the sidebar.
2. Click **Link this client**. Your browser opens the site's approval page. If it doesn't,
   the panel shows the address to visit.
3. Sign in if asked, check that the code on the page matches the one in the panel, and
   click **Approve**.
4. The panel connects by itself within a few seconds.

There's no key to copy. The plugin stores its link in RuneLite's settings as a secret
value. To unlink, revoke the client from your account page on the site, or clear
**Linked client key** in the plugin settings.

## What data it sends, and why

The plugin only talks to `www.gn0mehome.com`. It sends data about **your own logged-in
account only**. It never reads or sends other players' chat, names, gear or locations.

| When | What is sent | Why |
| --- | --- | --- |
| Every 5 minutes (adjustable, 5–60) | Your link token | To fetch your events, announcements, standings, points and prizes |
| When you level up | Skill name and new level | Clan points and the clan's Discord feed |
| When you finish a quest | Quest name | Clan points |
| Every 50 kills of a boss | Boss name and kill count | Clan points |
| When you finish a clue scroll | Clue tier | Clan points |
| When you get a pet | Your pet's name (from your own follower) | Clan points |
| Every 30 minutes while logged in | Account type, combat level, total level, total XP | Your profile on the site |
| When you click Check In | The event and the code word you typed | Event attendance |
| Staff only, when you click Mark Paid | Which payout, plus a screenshot of your game screen if "Staff: attach payout screenshot" is on | Proof of payment |
| Staff only, guided event creation | Which event was created in-game | So the site knows it's done |

Like any website, gn0mehome.com sees your IP address when the plugin connects. Nothing is
sent until you link the plugin to your account.

## Building and running locally

Requires JDK 11 or newer.

```bash
./gradlew build    # compile and run the tests
./gradlew run      # start a development RuneLite client with this plugin loaded
```

## License

BSD 2-Clause. See [LICENSE](LICENSE).
