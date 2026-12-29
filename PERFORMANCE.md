# WaterdogPE 2.0.4-souhi.3 performance and regression audit

[Raw measurements](benchmarks/souhi-3.csv) · [Test counts and traces](benchmarks/souhi-3.json) · [Plugin guidance](README.md#choose-a-mode-for-your-plugins)

## What the measurements show

We measured Java bytes allocated on the benchmark thread per encoded batch. Each packet carried 96 bytes.
The new option applies only to a single, exclusively owned, writable direct buffer with a usable reserved prefix.
For this case it saved 128 B per batch versus souhi.2 and 168 B versus the reference. The public default
keeps the previous representation for plugins that inspect composite buffers before compression.

| Median allocated bytes per batch | Official | souhi.2 | souhi.3 default | souhi.3 enabled |
| --- | ---: | ---: | ---: | ---: |
| 1 local packet | 240 | 200 | 200 | **72** |
| 1 forwarded packet rebuilt without a prefix | 240 | 240 | 240 | 240 |
| 16 local packets | 1,896 | 844 | 832 | 832 |
| 16 forwarded packets rebuilt without prefixes | 1,896 | 1,896 | 1,896 | 1,896 |

Each cell is the rounded median of four fresh JVMs. Each JVM used three warm-ups and seven measured rounds of
10,000 batches per round. Each CSV row reports that JVM's median time and median allocation. We rotated the
four configurations, using 64 JVM launches in total. The 16-packet local ranges overlap across fork builds.
The CSV retains timing data for inspection. Concurrent work and JIT compilation made those times too variable
to claim a CPU improvement. Unmodified compressed pass-through traffic bypasses this benchmark.

The test used Corretto 21.0.13 on Windows with a fixed 512 MiB heap and thread allocation counters.
It excludes native buffers and other threads. The results cannot establish a change in process RSS, GC pauses,
production throughput or player latency. The fraction of eligible traffic determines the real savings.

## Resource ownership

[PackLifetime](benchmarks/PackLifetime.java) opened actual ZIP archives, held strong references for inspection
and checked whether the ZIP reader could still access entries after cleanup. Each of six scenarios ran 12 loads
including the initial load. The probe closed any remaining archives itself after recording the results.

| Scenario | Archives created | Open after cleanup, official and souhi.2 | Open after cleanup, either souhi.3 mode |
| --- | ---: | ---: | ---: |
| One valid pack | 12 | 0 | 0 |
| Missing manifest | 24 | 12 | 0 |
| Duplicate UUID and version | 24 | 12 | 0 |
| Two versions of one UUID | 24 | 12 | 0 |
| Cache read failure | 24 | 12 | 0 |
| Duplicate plus another version | 36 | 24 | 0 |
| **Total** | **144** | **72** | **0** |

No archive was closed twice. All 96 outstanding chunk responses kept their bytes through reload or clear
and released their buffers. This measures explicit closure under controlled ownership. It does not imply
that 72 operating-system handles would remain open indefinitely after garbage collection.

## Compatibility checks

The reference was the [official revision](https://github.com/WaterdogPE/WaterdogPE/commit/8f1f54dcffd6fc02f056e4697656c64850018b86)
from snapshot `2.0.4-20261205.100351-160`, SHA-256 `b62e4984052018b9d18d7cadf338280188bdaef1540123032230e893d7625d33`.
The previous [souhi.2 JAR](https://github.com/souhiac/WaterdogPE/releases/tag/v2.0.4-souhi.2) had SHA-256
`8a2c5e3dc705835bb68f67eab27062e8a03e646074443c1098f7494ce77c86c2`.
The data files call those builds `upstream` and `released`. The two souhi.3 modes are `candidate` and `fast`.

- All 31,807 file paths match souhi.2. Only `BedrockBatchEncoder.class`, `PackManager.class` and
  `git.properties` changed. The two classes have identical public and protected declarations across all
  three builds. The measured encoder is byte-identical to the release encoder.
- Both modes passed 207 original tests, 231 previous fork tests, 239 current tests and nine versioned-pack
  tests from a local Waterdog-MV 0.1.0 snapshot. These suites overlap. The original and previous suites
  compiled against the reference JAR. Tests ran against one host JAR at a time with Netty leak detection
  set to paranoid. The snapshot checks cover the pack catalog and packet generation only.
- [BatchParity](benchmarks/BatchParity.java) matched bytes, flags, split boundaries and release counts across
  5,000 deterministic inputs, 37,811 packets and 22,395 output batches. The trace SHA-256 was
  `0641aff307d53e0811a316ef2b8695d31d7f39f8bc79161840f741553e87d657`.
  [FrameParity](benchmarks/FrameParity.java) matched the wire bytes of 960 frames each for raw Zlib,
  Snappy and no compression. [OrderProbe](benchmarks/OrderProbe.java) matched 50,000 queue operations over 100 sessions.
- Transport-WD 1.0.3 encoded and decoded 960 payloads per algorithm for Zlib and Zstandard, both with and
  without Netty Unsafe. The traces match the reference. The `transport-true` suffix means
  `io.netty.noUnsafe=true`. Separate network-isolated containers loaded Souhi 0.0.38 and Transport-WD
  1.0.3 and passed the UDP health check in both modes. External discovery was unavailable by design.
- The previous queue-limit and transfer-lifetime fixes held. The fork completed 100,000 scheduler submissions
  without loss in each configuration. The reference lost tasks in this run. Scheduling is timing dependent.

These checks do not cover every third-party plugin, live Bedrock clients, external signaling or sustained player load.
Before enabling the option on a custom pipeline, replay its handlers against both buffer types. Measure the
eligible batch share, RSS, direct memory and tail latency under the same traffic before sizing production servers.

## Reproduce the measurements

Run from the souhi.3 checkout with JDK 21 and the Java 17 toolchain available. Save the verified reference
and souhi.2 JARs as `upstream.jar` and `released.jar`. Use the release file or build the candidate locally.
Use `;` between classpath entries on Windows. The replay script adds no runtime dependency.

```sh
./gradlew build
cp build/libs/Waterdog.jar candidate.jar
javac -proc:none -cp released.jar -d build benchmarks/ProxyAllocations.java
for variant in upstream released candidate fast; do
  jar="$variant.jar"
  fast=false
  if [ "$variant" = fast ]; then jar=candidate.jar; fast=true; fi
  ./gradlew -I benchmarks/replay.gradle replay "-PproxyJar=$jar" "-Pfast=$fast"
  for count in 1 16; do
    for mode in local-batch forwarded-batch; do
      java -Xms512m -Xmx512m -Dio.netty.leakDetection.level=disabled \
        "-Dwaterdog.fastSinglePacketBatches=$fast" "-Dcount=$count" \
        -cp "build:$jar" ProxyAllocations "$mode"
    done
  done
done
```

Repeat the allocation runs four times in the order recorded in the CSV. The replay tasks cover the four
public probes above. The separate plugin checks require the matching external binaries and plugin test suites.
The following sections preserve the measurements for earlier releases.

# WaterdogPE 2.0.4-souhi.2 performance and regression audit

The comparison uses the [official revision](https://github.com/WaterdogPE/WaterdogPE/commit/8f1f54dcffd6fc02f056e4697656c64850018b86)
identified below and the [previous release](https://github.com/souhiac/WaterdogPE/releases/tag/v2.0.4-souhi.1)
with SHA-256 `76e24e7d76c464668c03ac951b1cf1c5b173f7a3d1c529e179de61fe76ec0e83`.
The four changed runtime classes keep their public and protected signatures. All dependency entries match .1.

## Transfer lifetime and regression checks

| Isolated scenario | Official | souhi.1 | souhi.2 |
| --- | ---: | ---: | ---: |
| Original tests, compiled against the official JAR | 207 passed | 207 passed | 207 passed |
| Previous fork tests | — | 222 passed | 222 passed |
| Current tests | — | — | 231 passed |
| Rejected batches still referenced after filling 2,048 slots | 1 | 1 | 0 |
| Connections captured by 32 delayed tasks at tick 1,199 | 32 | 32 | 0 |
| Missing tasks in one run with four producers and 100,000 submissions | 38 | 0 | 0 |

The task loss is timing dependent. The scheduler fix shipped in .1. Each transfer used a test connection with the
real player and scheduler, promoted it, then disconnected the player after 32 transfers. Inspection of the delayed
callbacks shows that .2 releases their references on completion, replacement, failure or disconnect. Small task
records still expire at tick 1,200. A late timeout cannot tear down an already promoted connection. Both queue limits
and the 60-second timeout remain unchanged. The packet-limit test also checks that an accepted tail is released once.

All three JARs produced the same 22,395 uncompressed output batches from 5,000 deterministic cases with 37,811 packets.
The SHA-256 over lengths, flags and bytes was `0641aff307d53e0811a316ef2b8695d31d7f39f8bc79161840f741553e87d657`.
A separate 100-session, 50,000-operation replay matched queue order, forwarding, flushing and close behavior.

## Allocation and pack measurements

| Local workload | souhi.1 | souhi.2 |
| --- | ---: | ---: |
| Synchronous event, 0 / 1 / 5 listeners, allocated bytes per dispatch | 40 / 72 / 40 | 0 / 32 / 0 |
| Cached ZIP, size lookups per 82 chunks | 82 | 0 |
| Cached ZIP, median time spent reading all chunks | 3.79 ms | 1.99 ms |
| Cached ZIP, thread allocations per pass | 8,426,088 B | 8,396,896 B |
| Direct buffer capacity per cached ZIP | 8,390,331 B | 8,390,331 B |

The dispatcher reuses the enum order. Each cached pack serves the size and bytes of the same loaded snapshot
until reload, even after an on-disk replacement. Each chunk still gets its own byte array. The uncached control
kept 82 size lookups with overlapping timing ranges. These measurements exclude network time, process RSS and live players.

Reproduce on JDK 21 with the previous release as `previous.jar` and the candidate as `build/libs/Waterdog.jar`.
Use the median of six JVMs per version. Each reports its median of nine rounds after warmup. The pack probe checks
every byte including the final partial chunk. The event probe checks every round's callback count.

```sh
javac -proc:none -cp previous.jar -d build benchmarks/EventProbe.java benchmarks/PackProbe.java
for pass in 1 2 3; do
  for jar in previous.jar build/libs/Waterdog.jar build/libs/Waterdog.jar previous.jar; do
    for probe in EventProbe PackProbe; do
      java -Xms512m -Xmx512m -cp "build:$jar" "$probe"
    done
  done
done
```

## Remaining work

1. Measure simultaneous downloads and direct memory across packs. A per-pack cache threshold leaves aggregate
   memory dependent on pack count. Sharing arrays needs explicit buffer ownership through encode and reload.
2. Measure repeated file opens on uncached downloads, plugin resource handles across reloads, and CDN client reuse.
3. Profile name lookups and event executor queueing with real plugins before changing matching or scheduling.
   Record RSS, direct buffers, GC pauses and p99 tick time under equal traffic before broader rollout.

---

# WaterdogPE 2.0.4-souhi.1 performance and regression audit

## Baseline and scope

The reference is [upstream 8f1f54d](https://github.com/WaterdogPE/WaterdogPE/commit/8f1f54dcffd6fc02f056e4697656c64850018b86).
The reference recipe's Waterdog.jar has SHA-256 `b62e4984052018b9d18d7cadf338280188bdaef1540123032230e893d7625d33`.
The Maven build numbered `2.0.4-20261205.100351-160` has the same digest.
A clean build initially resolved different Jackson classes from Maven Local and a newer Cloudburst common snapshot.
Local Maven resolution is now opt-in. The common module is constrained to the codec's timestamp.
Comparing the SHA-256 of every uncompressed JAR entry against the reference left four changed classes and
`git.properties`. No dependency class, native binary, service descriptor or default resource changed.

## Changes and invariants

| Owner | Change | Regression coverage |
| --- | --- | --- |
| [ClientPacketQueue](src/main/java/dev/waterdog/waterdogpe/network/connection/codec/client/ClientPacketQueue.java) | Accumulate directly into the next batch on the handler executor. An idle downstream no longer allocates a separate MPSC queue. | First and recurring 50 ms flushes, ordering before an existing batch, packet flags, wrapper release on close. |
| [ProxiedBedrockPeer](src/main/java/dev/waterdog/waterdogpe/network/connection/peer/ProxiedBedrockPeer.java) | Poll before borrowing a batch. An empty flush used to abandon the unused wrapper. | A queued probe still precedes the backend batch. The finally block still clears the scheduled flag and checks for a concurrent enqueue. |
| [BedrockBatchEncoder](src/main/java/dev/waterdog/waterdogpe/network/connection/codec/batch/BedrockBatchEncoder.java) | Use Cloudburst's reserved prefix for exclusive writable buffers. Retain the former separate header for forwarded or shared payloads. Frame before sharing each split batch. | Exact bytes, varint boundaries, read-only and shared buffers, independent indices, split limits, component counts, reference counts and flags. |
| [WaterdogScheduler](src/main/java/dev/waterdog/waterdogpe/scheduler/WaterdogScheduler.java) | Drop a second private task registry. The tick already holds the scheduled handler. Completion now cancels that handler directly. | Delays, repetition, cancellation callbacks, submission order, asynchronous execution, four concurrent producers. |

The full upstream test suite passed before the changes (207 tests). The fork passed 222 tests, including the original
transfer, login, pack, compression, protocol, metrics, rewrite, configuration and plugin error cases.
Packet admission, codec registrations, rewriting rules, limits, timeouts, compression and transport choices are unchanged.

## Microbenchmark results

Each cell is the median of three fresh JVMs for that case and JAR, alternating the two builds in ABBAAB order.
The [raw results](benchmarks/measurements.csv) record the median of seven rounds per JVM after three warm-ups.
Corretto 21.0.13 on Windows, 512 MiB fixed heap. ThreadMXBean counts Java thread allocations.
The batch cases construct 16 buffers of 96 bytes, then frame and release them through an EmbeddedChannel.
The forwarded case exercises reassembly without reserved space. Unchanged compressed batches bypass this work.

| Case | Reference B/op | Fork B/op | Reference ns/op | Fork ns/op |
| --- | ---: | ---: | ---: | ---: |
| Downstream queue construction | 4720 | 24 | 658.9 | 19.4 |
| Send batch with empty peer queue | 323 | 48 | 641.0 | 336.3 |
| Locally encoded batch | 1896 | 856 | 6693.9 | 5643.0 |
| Reassembled forwarded batch | 1896 | 1896 | 7725.0 | 6061.9 |

Timings are sensitive to JVM compilation and concurrent workloads. An exploratory run with all cases sharing a JVM
showed 1896–1920 B/op and overlapping times for the forwarded case. Treat that path as unchanged.
Queue construction measures one handler, not a player's total resident memory.

To reproduce, compile once against the reference JAR and select a single case on each launch.
Use `;` as the classpath separator on Windows. The CSV columns are build, case, ns/op and allocated bytes/op.

```sh
javac -proc:none -cp reference.jar -d build benchmarks/ProxyAllocations.java
for case in queue-construction empty-peer-flush local-batch forwarded-batch; do
  for jar in reference.jar build/libs/Waterdog.jar build/libs/Waterdog.jar reference.jar reference.jar build/libs/Waterdog.jar; do
    java -Xms512m -Xmx512m -Dio.netty.leakDetection.level=disabled -cp "build:$jar" ProxyAllocations "$case"
  done
done
```

## Follow-up candidates

| Area | Finding and next measurement |
| --- | --- |
| Session lifetime | [ProxiedPlayer.connect0](src/main/java/dev/waterdog/waterdogpe/player/ProxiedPlayer.java) schedules a 60-second watchdog capturing the connection and player. Profile retained objects after rapid reconnects. Cancelling a handler alone leaves its runnable in the delayed tick queue. Check pending, promoted and superseded attempts before changing ownership. |
| Packs | [ZipResourcePack.getChunk](src/main/java/dev/waterdog/waterdogpe/packs/types/ZipResourcePack.java) checks file size and copies each chunk, including cached packs. Compare cache hits, concurrent downloads, last chunks and reload lifetimes before sharing storage. |
| Startup | [ProxyServer.boot](src/main/java/dev/waterdog/waterdogpe/ProxyServer.java) builds codecs for every protocol after plugins register their updaters. Quantify startup heap by protocol and test concurrent first logins before considering lazy initialization. |
| Events and plugins | [EventManager](src/main/java/dev/waterdog/waterdogpe/event/EventManager.java) and the scheduler use elastic executors. Measure peak threads, callback delay and rejection semantics under slow listeners. [Plugin.getResourceFile](src/main/java/dev/waterdog/waterdogpe/plugin/Plugin.java) opens a JAR per call. Check handles across reloads. |
| Player and command lookups | [PlayerManager.getPlayer](src/main/java/dev/waterdog/waterdogpe/player/PlayerManager.java) lowercases names during a linear scan. Profile command traffic and preserve locale, case and matching rules before reindexing. |
| Network and logging | Preserve the decode path, transfer queue limits, compression strategy, event loops and logging configuration. Measure queue depth, direct memory and tail latency under actual RakNet and NetherNet traffic before changing them. |

These measurements exclude authenticated clients, real backend transfers, sustained player load, direct memory and
process RSS. Compare a pilot with the previous image under matching traffic before a fleet rollout. Retain the previous
image digest for rollback. Stop the pilot if packet order, pack transfers, admission, disconnects, memory or tick latency regress.
