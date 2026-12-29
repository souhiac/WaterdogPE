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
