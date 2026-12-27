<div align="center">

<img src="src/main/resources/assets/instant-install/icon.png" width="128" alt="">

# Instant Install

**Install mods without restarting the game.**

Minecraft 1.21.1 – 26.4.1 · Fabric · Windows, Linux and macOS

</div>

You are in your world and want a zoom mod. Open the list, type "zoom", press **Install** and keep playing. The mod already works.

![Browsing mods inside Minecraft](docs/list.png)

## What it does

- **Finds mods for you.** Search all of [Modrinth](https://modrinth.com) or browse by category. Only what fits your version of Minecraft is shown.
- **Installs them while you play.** If a mod needs other mods, it offers to install them too.
- **Changes how the game looks.** Resource packs are on as soon as they are downloaded. Shaders too, once you have [Iris](https://modrinth.com/mod/iris).
- **Keeps your mods in order.** Update, turn off or remove them in the same place.
- **Remembers sets of mods.** Save one as "Building" and another as "PvP", and switch between them with a click.
- **Takes your own files.** Drop mod jars onto the list to install them.
- **Keeps the game running.** If a mod you have just installed crashes, it is turned off and you play on.

| Read about a mod before you install it | Try another shader |
|---|---|
| ![The page of a mod with its pictures](docs/page.png) | ![Browsing shaders](docs/shaders.png) |

## Getting started

1. Install [Fabric](https://fabricmc.net/use/installer/) (Loader 0.20.1 or newer).
2. Put Instant Install, [Fabric API](https://modrinth.com/mod/fabric-api) and [Mod Menu](https://modrinth.com/mod/modmenu) into your `mods` folder. Take the file made for your version of Minecraft.
3. In the game, open **Mods**, select **Instant Install** and press its settings button.

Everything you install is saved, so it is still there the next time you play.

## Does it work with every mod?

With most of them. Instant Install checks each mod first and tells you if it needs more than a click:

| The mod... | What happens |
|---|---|
| changes the interface, sounds, controls and so on | It works right away. |
| adds blocks, items or mobs | After you agree, your world is saved and closed, the mod is loaded, and the world opens again. |
| changes how Minecraft starts, like Iris or Lithium | It is downloaded and works after a restart. |

No check is perfect, so **back up worlds you care about** before you add blocks or items to them.

## Performance

Most mods are ready in a second or two, and the game stops for less than half a second.

<details>
<summary>How long 20 popular mods take</summary>

| Mod | Ready after |
|---|---|
| [Mouse Tweaks](https://modrinth.com/mod/mouse-tweaks) | 0.3 s |
| [Clumps](https://modrinth.com/mod/clumps) | 0.3 s |
| [More Chat History](https://modrinth.com/mod/morechathistory) | 0.4 s |
| [Controlling](https://modrinth.com/mod/controlling) | 0.4 s |
| [Continuity](https://modrinth.com/mod/continuity) | 0.5 s |
| [AppleSkin](https://modrinth.com/mod/appleskin) | 0.5 s |
| [BetterF3](https://modrinth.com/mod/betterf3) | 0.5 s |
| [Sound Physics Remastered](https://modrinth.com/mod/sound-physics-remastered) | 0.6 s |
| [Shulker Box Tooltip](https://modrinth.com/mod/shulkerboxtooltip) | 0.6 s |
| [Chat Heads](https://modrinth.com/mod/chat-heads) | 1.0 s |
| [Language Reload](https://modrinth.com/mod/language-reload) | 1.1 s |
| [Dynamic FPS](https://modrinth.com/mod/dynamic-fps) | 1.2 s |
| [OptiGUI](https://modrinth.com/mod/optigui) | 1.4 s |
| [3D Skin Layers](https://modrinth.com/mod/3dskinlayers) | 1.5 s |
| [Essential](https://modrinth.com/mod/essential) | 1.5 s |
| [Not Enough Animations](https://modrinth.com/mod/not-enough-animations) | 1.7 s |
| [Carry On](https://modrinth.com/mod/carry-on) | 1.7 s |
| [Simple Voice Chat](https://modrinth.com/mod/simple-voice-chat) | 2.1 s |
| [No Chat Reports](https://modrinth.com/mod/no-chat-reports) | 2.5 s |
| [ImmediatelyFast](https://modrinth.com/mod/immediatelyfast) | 2.7 s |

Measured once per mod with Instant Install 1.0.2 and Minecraft 26.3 in an open world on a Ryzen 5 5600, each mod alone in a fresh game.

</details>

## Questions

**Can I also turn off, update or remove mods without a restart?**
Usually yes. If a mod can't be changed while the game is running, Instant Install tells you, and the change is made at the next start.

**Does the server need it?**
No, it is only for your game. Mods that add content still have to be on the server too, as always.

**A mod breaks my game. What now?**
Delete its file from the `mods` folder if the game doesn't start. Then please [tell us](https://github.com/efetutorial/InstantInstall/issues) the name and version of the mod and attach your `latest.log`.

## For developers

You need JDK 25, CMake 3.28, Ninja and GCC 16 or another C++23 compiler that supports modules. Every version of Minecraft has its own branch:

```bash
git clone -b 26.4.1 https://github.com/efetutorial/InstantInstall.git
cd InstantInstall
./gradlew build
```

The result in `build/libs` works only on the system you built it on. Files for all systems are made by [GitHub Actions](.github/workflows/build.yml).

Java can change the code of a running class, but it can't add fields or methods to it, which is what mods do. The core of [ModInjector](https://github.com/efetutorial/ModInjector) gets around that: [`core`](core) loads the mods, [`native`](native) works inside the Java machine, and [`src`](src) is everything you see in the game.

## License

[GPL-3.0](LICENSE)
