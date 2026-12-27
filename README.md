# Instant Install

**Install Fabric mods, resource packs and shaders without leaving the game.**

You are in your world and want a zoom mod. Normally you would save, quit, open a browser, download a file, find the `mods` folder and start Minecraft again. With Instant Install you open its list of mods, type "zoom", press **Install**, and keep playing. The mod already works.

![Searching for mods inside Minecraft](docs/list.png)

## How to use it

1. Open [Mod Menu](https://modrinth.com/mod/modmenu), select **Instant Install** and press its settings button.
2. Search [Modrinth](https://modrinth.com), pick a category, or just look through the most popular mods.
3. Press **Install**, or click the mod first to see its description and pictures.

![The page of a mod with its pictures](docs/page.png)

That's all. If it needs other mods, Instant Install offers to install them too. Everything is saved to your `mods` folder, so it is still there the next time you start the game. So are its settings and keys.

## What else it can do

- **Manage your mods.** Press **Installed** to see only the mods you have. Update them or turn them off and on there, or click one to remove it.
- **Change how the game looks.** Choose **Resource packs** or **Shaders** instead of **Mods** next to the search. They are on as soon as they are downloaded, and one click turns them off. Shaders need [Iris](https://modrinth.com/mod/iris): Instant Install offers to download it, then you restart the game once.
- **Install files you already have.** Drop jars from your computer on the list of mods. Instant Install shows you what they are and asks before it installs them.
- **Switch between sets of mods.** Press **Profiles** and save the mods that are on now under a name, such as "Building" or "PvP". One click brings them back later. Instant Install tells you first what goes on, what goes off and what has to wait for a restart.

## Will every mod work?

Most will. Some need a bit more, and Instant Install tells you before it does anything:

| The mod... | What Instant Install does |
|---|---|
| changes the interface, sounds, controls and so on | Loads it right away. |
| adds blocks, items or mobs | Asks to close your world first, so that nothing in it breaks. Then loads the mod and opens the world again. |
| changes something Minecraft sets up only at startup, like Lithium | Offers to download it. It will work the next time you start the game. |

Instant Install finds this out by looking at what the mod changes. If the mod can't be loaded after all, Instant Install undoes the changes and offers to download it instead. And if a mod you have just installed crashes the game, Instant Install turns off that mod and you keep playing.

Still, no check is perfect. **Back up worlds you care about**, especially before adding blocks and items to them.

## What you need

- Windows, Linux or macOS on a 64-bit Intel, AMD or ARM processor
- Minecraft 1.21.1 – 26.4.1
- Fabric Loader 0.20.1 or newer
- [Fabric API](https://modrinth.com/mod/fabric-api)
- [Mod Menu](https://modrinth.com/mod/modmenu)

Each Minecraft version has its own file and its own branch in this repository.

## Questions

**Can I turn off or remove a mod without restarting?**
Usually yes, even if it was there when the game started. The game stops using it right away, but its keys and commands stay until you restart. Mods that add blocks or items, keep data in your worlds or change how Minecraft starts are off after a restart, and Instant Install tells you so.

**Can I update a mod without restarting?**
Often yes. Instant Install replaces the old version while you play. If the mod can't be replaced safely, the new version is used after a restart, and Instant Install tells you so.

**Can I turn some of this off?**
Yes, press **Settings** in the list of mods.

**Does the server need Instant Install?**
No, it is only for your game. Mods that add content still have to be on the server too, as always.

**I found a mod that breaks the game.**
Please [open an issue](https://github.com/efetutorial/InstantInstall/issues) with the name and version of the mod and your `latest.log`. Usually it is enough to add one line to the list of mods that need a restart.

## Building it yourself

You need JDK 25, CMake 3.28, Ninja and GCC 16 (or another C++23 compiler that supports modules).

```bash
git clone -b 26.4.1 https://github.com/efetutorial/InstantInstall.git # the branch is the version of Minecraft
cd InstantInstall
./gradlew build
```

The mod appears in `build/libs`. It works only on the system you built it on, because it contains a small native library.

The file for Windows, Linux and macOS is made by [GitHub Actions](.github/workflows/build.yml): each system builds its own library, then all of them are put into one mod with `./gradlew build -Pnatives=<folder>`.

## How does this even work?

Java can replace the code of a class that is already running, but it can't add new fields or methods to it, and that is exactly what mods do. Instant Install uses the core of [ModInjector](https://github.com/efetutorial/ModInjector), which moves everything new to separate classes and redirects the code there. The game never notices.

- [`src`](src) is what you see: the screen, the search and the checks of mods.
- [`core`](core) loads the mods.
- [`native`](native) is a C++ library that gives the core access to the insides of the Java machine.

<details>
<summary>Running the native tests</summary>

```bash
cmake -G Ninja -S native -B build-tests -DMODINJECTOR_TESTS=ON
cmake --build build-tests
ctest --test-dir build-tests --output-on-failure
```

</details>

## License

[GPL-3.0](LICENSE)
