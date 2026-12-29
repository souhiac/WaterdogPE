# WaterdogPE for Souhi

[![Build and test](https://github.com/souhiac/WaterdogPE/actions/workflows/build.yml/badge.svg)](https://github.com/souhiac/WaterdogPE/actions/workflows/build.yml)
[Download Waterdog.jar](https://github.com/souhiac/WaterdogPE/releases/latest/download/Waterdog.jar) · [Release history](https://github.com/souhiac/WaterdogPE/releases) · [Performance evidence](PERFORMANCE.md)

This fork of [WaterdogPE](https://github.com/WaterdogPE/WaterdogPE) connects Minecraft Bedrock players to backend
servers. Souhi maintains a tested build for its proxy fleet. The fork reduces temporary allocations, releases
pack archives on reload and limits how long completed transfers keep player connections in memory.

## Player languages in 2.0.4-souhi.4

Waterdog selects a language from Bedrock's `LanguageCode` when a player connects. Switching backend servers
keeps the selection. Reconnect after changing the game language. The [29 bundled catalogues](src/main/resources/waterdog/lang)
cover connection messages, built-in command descriptions, help, permission feedback and diagnostics. The proxy
requires no resource pack or external translation service.

- Exact regions win. The proxy accepts `fr-CA` and `fr_CA`, for example. It keeps both Chinese writing systems
  and both Portuguese variants separate. Missing or unsupported codes fall back to English.
- An administrator's custom `lang.ini` templates and plugin overrides keep their global meaning. The managed image
  uses short connection messages that omit backend names and exception details. Backend kick text passes through
  unchanged. Pre-login status codes and the server list retain their existing handling.
- Command permissions, aliases and executable names stay stable. Plugins receive canonical command data before
  the outgoing copy is localized. Free text from plugins and backend servers stays as supplied.
- Plugin authors can call `player.getPlayerLanguage().getCode()` to select their own catalogue. Use
  `player.localizeCommands(packet)` on a manually refreshed command list and send the returned packet.
  Existing global translation APIs keep their behavior.

Automatic selection is enabled by default. To use the server language for everyone, set
`WATERDOG_PLAYER_LOCALES=false` or pass `-Dwaterdog.playerLocales=false` at startup. The JVM property wins.

Run `./gradlew test --tests '*PlayerLanguageTest' --tests '*PlayerLocaleTest'` to verify catalogue parity,
packet encoding, plugin text and command refresh behavior. These tests run without a game client.

## Performance changes in 2.0.4-souhi.3

- **Resource packs** — The manager closes rejected archives and displaced versions, including packs left in
  the version index after an unregister. A plugin that registers the same object again during a rebuild keeps it open.
- **Batch encoding** — An optional path reuses reserved header space for one locally encoded packet. It avoids
  allocating the outer composite buffer. The public JAR keeps the previous buffer type by default.

| Measured case | Official 2.0.4 snapshot | souhi.2 | souhi.3 default | souhi.3 enabled |
| --- | ---: | ---: | ---: | ---: |
| One local 96-byte packet, allocated bytes per batch | 240 | 200 | 200 | **72** |
| One forwarded 96-byte packet, allocated bytes per rebuilt batch | 240 | 240 | 240 | 240 |
| ZIP archives still open after cleanup, out of 144 | 72 | 72 | **0** | **0** |

Enabling the option saved **128 bytes per eligible batch (64%)** compared with souhi.2 in the local benchmark.
These figures describe Java allocations and explicit archive closure. They do not predict process RAM, latency
or player capacity. See the [method, results and limits](PERFORMANCE.md), [raw measurements](benchmarks/souhi-3.csv)
and [regression traces](benchmarks/souhi-3.json).

## Install or upgrade

Use a fresh directory for the first run. For an upgrade, back up your configuration, plugins and packs, keep
the previous JAR and test a copy of the server with your plugins before switching traffic. The proxy targets
Java 17. Souhi runs the managed image on Java 21.

```sh
gh release download v2.0.4-souhi.4 --repo souhiac/WaterdogPE --pattern Waterdog.jar
gh api repos/souhiac/WaterdogPE/releases/tags/v2.0.4-souhi.4 --jq '.assets[] | select(.name == "Waterdog.jar") | .digest'
sha256sum Waterdog.jar
```

Compare the printed SHA-256 values before running `java -jar Waterdog.jar`. On Windows, use
`Get-FileHash Waterdog.jar -Algorithm SHA256`. Follow the [upstream setup guide](https://docs.waterdog.dev/waterdogpe-setup/starting-waterdog)
to configure listeners and backend servers. Review the [server compatibility notes](https://docs.waterdog.dev/waterdogpe-setup/software-compatibility)
before connecting players.

## Choose a mode for your plugins

| Plugin behavior | Recommendation |
| --- | --- |
| Uses Waterdog events, commands or the public pack API | Start with the default. Test transfers, pack downloads and reloads with your versions. |
| Reads a Netty `ByteBuf` before compression | Test both modes. Keep retained views alive until the consumer releases them. |
| Casts the batch to `CompositeByteBuf`, enumerates components or relies on buffer identity | Keep the option off. The optimized path can return a retained slice. |
| Uses a custom pack loader | Make `close()` safe for partially loaded packs. After removal, reacquire the current pack from the manager. |

Enable the option at process startup with `WATERDOG_FAST_SINGLE_PACKET_BATCHES=true` or run

```sh
java -Dwaterdog.fastSinglePacketBatches=true -jar Waterdog.jar
```

The JVM property takes precedence over the environment variable. Use `-Dwaterdog.fastSinglePacketBatches=false`
to restore the default behavior in an image that enables it. The setting is read when the encoder class loads.
Shared, read-only, split and multi-packet batches retain their existing handling. A buffer without a suitable
reserved prefix also takes the existing path.

Both modes passed the original proxy suite and the fork tests. The audit also exercised the bundled Souhi
and Transport plugins, versioned resource packs and Netty handlers. Third-party plugins that patch internal
classes or depend on a particular representation still need their own integration tests.
[Report a fork issue](https://github.com/souhiac/WaterdogPE/issues) with the build tag, Java version, plugin versions,
mode and a minimal reproduction. Remove addresses, keys and player data from logs.

## Build and develop plugins

```sh
git clone https://github.com/souhiac/WaterdogPE.git
cd WaterdogPE
./gradlew build
```

On Windows use `gradlew.bat build`. The output is `build/libs/Waterdog.jar`. See [compiling from source](COMPILING.md)
and [replaying the benchmarks](PERFORMANCE.md#reproduce-the-measurements). For a plugin that needs this exact
build, place the verified JAR in `libs/` and use `compileOnly(files("libs/Waterdog.jar"))` in Gradle Kotlin DSL.
The proxy supplies these classes at runtime. The upstream Maven snapshot can change independently of this fork.

## Credits and license

WaterdogTEAM and the [upstream contributors](https://github.com/WaterdogPE/WaterdogPE/graphs/contributors) created
WaterdogPE. It uses [Cloudburst Protocol](https://github.com/CloudburstMC/Protocol) for Bedrock networking.
This fork retains the [GNU General Public License, version 2](LICENSE).
