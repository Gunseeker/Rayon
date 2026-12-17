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

The publication coordinate is `dev.lazurite:rayon-neoforge:1.13.0+1.21.1`. Use a local Maven publication or composite checkout for paired development. The generated binary declares `rayon` as its mod ID and contains the Java binding as a NeoForge Jar-in-Jar dependency with an exact ABI version. Native resources remain in the Rayon JAR and are extracted under the active game directory when Rayon starts. Windows x64 and Linux x64 release natives are included.

The `EntityPhysicsElement`, `EntityRigidBody`, `MinecraftShape`, `Convert`, and collision-event registration surfaces used by Dropz remain in their original Rayon packages. Declare a required Rayon dependency in the consuming mod's metadata. Dropz: Redropped uses the Rayon binary as its Jar-in-Jar input and tests the nested native binding through the packaged mod.

### Changes for Dropz

- Use `ModelPattern` from `dev.lazurite.rayon.api.model` in place of Transporter's `Pattern`. Quad points are Minecraft `Vec3` values. `MinecraftShape` accepts this type for model-derived shapes.
- Call `ClientModelCapture.captureGroundItem(ItemStack)` from physical-client code for cached ground-model geometry. Use `ModelPatterns.getItem(Level, Item)` on the server for the base item pattern and retain a fallback body while geometry is missing. Component-driven geometry can differ on the client while stacks of the same item share a server collider.
- Fast convex bodies use continuous collision detection. Rayon populates the swept terrain snapshot before the first Bullet substep of each game tick. Block updates wake affected bodies and can recover from an overlap with the new voxel geometry.
- Nearby living entities, boats and minecarts use one-way kinematic proxies for bodies whose physics elements allow vanilla entity collisions. Moving side contacts transfer measured momentum and top contacts provide traction. Moving piston shapes follow vanilla block progress, with stronger launches from moving slime blocks. Rayon follows fluid entry through the physics step and lets bodies opt in to lava physics.
- Replace Dropz's remaining Toolbox math and tick hooks with JOML, Minecraft vectors, and NeoForge events. Rayon’s typed callback lists retain `.register(listener)`. Simulation steps and collision callbacks run on the physics worker. Keep inventory and entity mutation on the game thread via `getParentExecutor()`.
- `Rayon.serverHasRayon()` reports the negotiated Rayon movement and property channels on the current client connection. Dropz needs its own capability check for servers with Rayon alone. The NeoForge payloads use protocol version `1`.
- Entity bodies follow server level visibility and client level join and leave events. First-tracking snapshots and transitions between rest and motion are sent to compatible peers. Resting snapshots hold the server pose when local support differs. Construct a fresh body when recreating a physics entity in a different level. Entity physics elements can publish an updated vanilla frame and accept external motion through the new `EntityPhysicsElement` hooks. Placed-block friction derives from Minecraft's slipperiness where a block has no explicit Rayon material.

## Provenance

This port continues Lazurite's MIT-licensed Rayon. Its original notice is in [LICENSE](LICENSE). The packaged Libbulletjme 17.4.0 notice includes Bullet's native code license. The 1.21-era Physics Toys port was used as a reference for server-side hooks and native packaging. [Libbulletjme notice](src/main/resources/META-INF/LICENSE-Libbulletjme.txt) · [Physics Toys port](https://github.com/Patbox/PhysicsToys/pull/4)
