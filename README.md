<div align="center">
  <img src="https://raw.githubusercontent.com/SkriptLang/Skript/master/.github/assets/Cover.jpg" alt="Skript">
</div>

<br>

<div align="center">

[![Latest release](https://img.shields.io/github/v/release/SkriptLang/Skript?label=Version&color=orange)](https://github.com/SkriptLang/Skript/releases)
[![Docs](https://img.shields.io/badge/docs-docs.skriptlang.org-orange?label=Docs)](https://beta-docs.skriptlang.org/)
[![Discord](https://img.shields.io/badge/chat-on%20Discord-5865F2?label=Chat&logo=discord&logoColor=white)](https://discord.gg/ZPsZAg6ygu)
[![GitHub downloads](https://img.shields.io/github/downloads/SkriptLang/Skript/total?label=GitHub%20Downloads&logo=github&logoColor=white)](https://github.com/SkriptLang/Skript/releases)
[![Modrinth downloads](https://img.shields.io/modrinth/dt/xFNYAvMk?label=Modrinth%20Downloads&logo=modrinth&logoColor=white)](https://modrinth.com/plugin/skript)
[![Hangar downloads](https://img.shields.io/hangar/dt/Skript?label=Hangar%20Downloads&logo=data:image/svg%2Bxml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNDEgMjI0LjUiPjxwYXRoIGZpbGw9IiNmZmYiIGQ9Ik0xNjMuNSAxMDMuMmMtOS43LTMuNi0yNCAxMC4yLTMxIDMxLjRhODMuOSA4My45IDAgMCAwLTMuNSAzNS45bC00LjUtMS45Yy04LjYtMjYuNy0zLjgtNTUuOSAxMS4xLTc3WiIvPjxwYXRoIGZpbGw9IiNmZmYiIGQ9Im0xNjkuOCAxNDguOC0zMy4yLTEzLjdjNi4xLTE4LjUgMTcuNC0yOS42IDI0LjctMjkuNmE3LjggNy44IDAgMCAxIDIuMi40bC42LjNjMi42IDEuMiAxMC41IDggNS43IDQyLjZNMTU3LjkgNjYuN2E3My40IDczLjQgMCAwIDAtMjUuOCAyMy40Yy0xNC42IDIxLjItMTkuNiA0OS45LTEyIDc2LjdhODIuMiA4Mi4yIDAgMCAwIDMuMyA5LjVsLTQ0LjUtMTguNGMtMTYuOC00MS4yLTEuNC05MC4zIDM0LjUtMTA5LjdaIi8%2BPC9zdmc%2B)](https://hangar.papermc.io/SkriptLang/Skript)
[![Servers](https://img.shields.io/bstats/servers/722?label=Servers&logo=hangar&logoColor=white)](https://bstats.org/plugin/bukkit/Skript/722)

</div>

---

**Skript** is a scripting language for Minecraft [Paper](https://papermc.io/) servers, which allows server owners to modify their server using plain English.

```applescript
on join:
    send "Welcome, %player%" to player

command /sethome:
    trigger:
        set {home::%player's uuid%} to player's location
        send "Home saved!" to player

command /home:
    trigger:
        if {home::%player's uuid%} is set:
            teleport player to {home::%player's uuid%}
            send "Teleported you to your home!" to player
        else:
            send "You don't have a home." to player
```

Skript comes with hundreds of built-in syntaxes for blocks, entities, inventories, particles, commands and much more.\
If Skript can't do something, an [addon](#addons) probably can.

## Requirements

Skript requires [Paper](https://papermc.io/downloads/paper) to run. Folia, Spigot, and Bukkit are **not** supported.

Skript supports the Minecraft version that was current 18 months before its latest release, and all newer versions.\
For example, if Skript's latest release is from January 2027, the Minecraft version that was current in July 2025 is the oldest supported version.

New Minecraft versions will usually work with existing versions of Skript, but with limited support for new content. Support for new versions will be added as soon as possible, according to the release schedule.

## Download

Skript is only available for download on [GitHub](https://github.com/SkriptLang/Skript/releases/latest), [Modrinth](https://modrinth.com/plugin/skript), and [Hangar](https://hangar.papermc.io/SkriptLang/Skript). Do **not** download Skript from elsewhere.\
Release notes are available in the [Releases page](https://github.com/SkriptLang/Skript/releases)

Skript releases a major feature update 4 times per year, with monthly patches in between. See the [release model](CLOCKWORK_RELEASE_MODEL.md) for details.

## Documentation

Information about every syntax, tutorials, and API docs are available at **[docs.skriptlang.org](https://beta-docs.skriptlang.org/)**.

## Community

Need help with a script? Start with the [docs](#documentation), then ask:

- [Official Skript Discord](https://discord.gg/ZPsZAg6ygu)
- [skUnity Forums](https://forums.skunity.com)
- [skUnity Discord](https://discord.gg/0l3WlzBPKX7WNjkf)
- [Skript Chat Discord](https://discord.gg/V4qFVnh)

Looking for documentation about addons?

- [skUnity Docs](https://docs.skunity.com/)
- [SkriptHub Docs](https://skripthub.net/docs)
- [skdocs](https://skdocs.org/)

These communities are run independently of the Skript team. Please don't report their issues here.

## Help Us Test

**Want to test upcoming releases?** Join the [Official Testing Discord](https://discord.gg/ZPsZAg6ygu), and whenever we start testing new features/releases you will be the first to know.

## Contributing

- Read the [contribution guidelines](.github/contributing.md) before opening an issue or pull request.
- If you are contributing Java code, follow our [code conventions](code-conventions.md).
- Branch layout is available in [branches.md](branches.md). Use `dev/feature` for features and breaking changes, and `dev/patch` for fixes.
- Found a security issue? Report it privately via [GitHub security advisories](https://github.com/SkriptLang/Skript/security/advisories/new) instead of the public tracker.

## Addons

Plugins can add new syntaxes to Skript to extend it. You can find addons on [community](#community) and other plugin websites.

Addons are maintained by their authors, not by the Skript team. When reporting a bug, try to reproduce it **without addons** first. If it is an issue with an addon, do not report it here.

## Using Skript as a dependency

**Gradle**

```kotlin
repositories {
    maven("https://repo.skriptlang.org/releases")
}

dependencies {
    compileOnly("org.skriptlang:skript:2.18.0")
}

// For 2.17.2 and older
dependencies {
    compileOnly("com.github.SkriptLang:Skript:2.17.2")
}
```

**Maven**

```xml
<repositories>
    <repository>
        <id>skript-releases</id>
        <url>https://repo.skriptlang.org/releases</url>
    </repository>
</repositories>

<dependency>
    <groupId>org.skriptlang</groupId>
    <artifactId>skript</artifactId>
    <version>2.18.0</version>
    <scope>provided</scope>
</dependency>

<!-- For 2.17.2 and older -->
<dependency>
    <groupId>com.github.SkriptLang</groupId>
    <artifactId>Skript</artifactId>
    <version>2.17.2</version>
    <scope>provided</scope>
</dependency>
```

If dependency resolution fails on `paper-api`, add Paper's repository as well:

**Maven**

```xml
<repository>
    <id>papermc</id>
    <url>https://repo.papermc.io/repository/maven-public/</url>
</repository>
```

**Gradle**

```kotlin
maven("https://repo.papermc.io/repository/maven-public/")
```

Skript's API is not guaranteed stable between feature releases. Pin the version you build
against and test addons against each new release you intend to support.

## Building from source

Requires **JDK 25**. The `skript-aliases` submodule is required, so clone recursively:

```bash
git clone --recurse-submodules https://github.com/SkriptLang/Skript.git
cd Skript
./gradlew clean build   # gradlew.bat on Windows
```

The plugin jar is written to `build/libs/Skript-<version>.jar`.

### Compiling Modules

Parts of Skript are provided as Gradle subprojects. They require Skript, so they are compiled after it has been built.
For this reason, if you want them embedded in Skript jar, you must re-package it after compiling once. For example:
```
./gradlew jar
```
Note that modules are not necessary for Skript to work. Currently, they are only used to provide compatibility with old WorldGuard versions.

### Running tests

Skript has some tests written in Skript. Running them requires a Minecraft server, but our build script will create one for you.
Running the tests is easy:
```
./gradlew (quickTest|skriptTest|skriptTestJava21|skriptTestJava25)
./gradlew (JUnitQuick|JUnitJava21|JUnitJava25)
```

`quickTest` runs the test suite on newest supported server version.\
`skriptTestJava21` (1.21.7+) runs the tests on Java 21 supported versions.\
`skriptTestJava25` (26.1+) runs the tests on Java 25 supported versions.\
`skriptTest` runs the tests on all versions.

Likewise, the JUnit tasks run the JUnit suite on the respective versions.

By running the tests, you agree to [Mojang's End User License Agreement](https://www.minecraft.net/en-us/eula).

### Releasing

```
./gradlew clean build
./gradlew <flavor>Release
```
Available flavors are `github` and `nightly`. Please do not abuse flavors by compiling your own test builds as releases.

## License

Skript is licensed under the **GNU General Public License v3.0** see [LICENSE](LICENSE).\
Contributors may additionally release their code under the MIT License. see [LICENSING.md](LICENSING.md).

Skript began as Njol's original plugin, continued through Mirreski's fork, and is now maintained by the SkriptLang team and [contributors](https://github.com/SkriptLang/Skript/graphs/contributors).

---

[![Avatars of Skript contributors](https://contrib.rocks/image?repo=SkriptLang/Skript&max=300&columns=30)](https://github.com/SkriptLang/Skript/graphs/contributors)
