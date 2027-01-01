# PhonePal (Fabric, Minecraft 1.21.11)

A phone-shaped friends menu. Open it with **O** in game, or the **📱 Social** button on the
title, pause and multiplayer screens. Works with offline ("cracked") usernames because
PhonePal has its own accounts.

## 1. Get the mod jar

No PC setup: create a GitHub repo, upload everything in this folder (keep `.github`),
open **Actions**, open the finished run and download `phonepal-jar`. Use the jar
without `-sources` in its name.

On your PC instead: install JDK 25 and Gradle 9.9.4, then run `gradle build` inside `mod/`.
The jar appears in `mod/build/libs/`.

Install Fabric Loader for 1.21.11, then put this jar **and Fabric API** in `.minecraft/mods`.
Each friend does the same.

## 2. Put the friend server online (free, Cloudflare)

1. Upload this folder to GitHub and make a free account at dash.cloudflare.com.
2. **Workers & Pages** > **Create** > import your GitHub repository.
3. Project name `phonepal`, root directory `cloud`, deploy command `npx wrangler deploy`.
4. Deploy. You get an address like `https://phonepal.yourname.workers.dev`.

Put that address in the phone's "Friend server" box. Everyone uses the same one.

The free plan allows 100,000 requests a day. The mod checks in every 10 seconds, so that is
about 270 hours of play per day, shared by all your friends. It resets at 00:00 UTC.

`server/server.js` is the alternative for running it on your own machine (`node server.js`).

## 3. Use it

Sign up, then add friends by their PhonePal name under **Requests**. They accept, and you see:
offline, online (in menus), in a world, or on a server with its IP (Copy IP / Join).

**Settings** lets you hide your server IP or appear offline. Only accepted friends see your status.
