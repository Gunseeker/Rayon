# Rayon for NeoForge

Rayon is a rigid-body simulation library for Minecraft 1.21.1 on NeoForge. It supplies per-level Bullet spaces, block-model collision geometry, and synchronized entity bodies for mods such as Dropz: Redropped.

## Build and validate

Use Java 21 and NeoForge 21.1.268 or a later 21.1.x release. The Gradle wrapper builds the mod without the original Lazurite Maven repository.

```sh
./gradlew clean build
./gradlew runGameTestServer
./gradlew runClientSmoke
./gradlew runClient
./gradlew runServer
```

On Windows, use `gradlew.bat`. The distributable JAR is under `build/libs/`. Game tests load the packaged Rayon JAR from an isolated mods directory and use a separate development-only mod for their fixture. The fixture is excluded from the distributable JAR.

## Integrate with another mod

The publication coordinate is `dev.lazurite:rayon-neoforge:1.8.0+1.21.1`. Use a local Maven publication or composite checkout for paired development. The generated binary declares `rayon` as its mod ID and contains the Java binding as a NeoForge Jar-in-Jar dependency with an exact ABI version. Native resources remain in the Rayon JAR and are extracted under the active game directory when Rayon starts. Windows x64 and Linux x64 release natives are included.

The `EntityPhysicsElement`, `EntityRigidBody`, `MinecraftShape`, `Convert`, and collision-event registration surfaces used by Dropz remain in their original Rayon packages. Declare a required Rayon dependency in the consuming mod's metadata. A future Dropz distribution can use the Rayon binary as its Jar-in-Jar input and should test that NeoForge discovers the nested binding through the final artifact.

### Changes for Dropz

- Use `ModelPattern` from `dev.lazurite.rayon.api.model` in place of Transporter's `Pattern`. Quad points are Minecraft `Vec3` values. `MinecraftShape` accepts this type for model-derived shapes.
- For a block item, call `ClientModelCapture.captureItem(ItemStack, PoseStack)` from physical-client code. It returns the captured pattern or `null` when capture is unavailable. Call `ModelPatterns.getItem(Level, Item)` on the server to retrieve the received shape. Preserve the fallback body shape while geometry is missing. The port still indexes block-item geometry by item within a level. Stacks with the same item and different component-driven geometry can share a server-side pattern.
- Replace Dropz's remaining Toolbox math and tick hooks with JOML, Minecraft vectors, and NeoForge events. Rayon’s typed callback lists retain `.register(listener)`. Simulation steps and collision callbacks run on the physics worker. Keep inventory and entity mutation on the game thread via `getParentExecutor()`.
- `Rayon.serverHasRayon()` reports the negotiated Rayon movement and property channels on the current client connection. Dropz needs its own capability check for servers with Rayon alone. The NeoForge payloads use protocol version `1`.
- Entity bodies follow server level visibility and client level join and leave events. First-tracking snapshots are sent to compatible peers, while other peers receive vanilla movement updates. Construct a fresh body when recreating a physics entity in a different level.

## Provenance

This port continues Lazurite's MIT-licensed Rayon. Its original notice is in [LICENSE](LICENSE). The packaged Libbulletjme 17.4.0 notice includes Bullet's native code license. The 1.21-era Physics Toys port was used as a reference for server-side hooks and native packaging. [Libbulletjme notice](src/main/resources/META-INF/LICENSE-Libbulletjme.txt) · [Physics Toys port](https://github.com/Patbox/PhysicsToys/pull/4)
