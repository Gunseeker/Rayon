# Rayon

Rayon is an embeddable rigid-body physics library for Minecraft 1.21.1 on NeoForge. It supplies per-level Bullet simulation, terrain geometry, collision events, and synchronized entity bodies for mods such as [Dropz: Redropped](https://github.com/Gunseeker/Dropz-Redropped).

## Requirements and installation

Use **Java 21** and **NeoForge 21.1.268 or later in the 21.1.x series**. Windows x64 and Linux x64 release natives are included. Download the standalone `rayon-1.14.0+1.21.1.jar` and place it in `mods` if a mod requires a separate installation. Mods that embed Rayon through NeoForge Jar-in-Jar already supply the library. [GitHub Releases](https://github.com/Gunseeker/Rayon/releases)

## Build from source

Use the included wrapper on the `neoforge-1.21.1` branch. The Gradle build resolves NeoForge and Libbulletjme through the standard repositories. Builds and test worlds are local.

```sh
./gradlew clean build
./gradlew runGameTestServer
```

```powershell
.\gradlew.bat clean build
.\gradlew.bat runGameTestServer
```

The standalone and sources JARs go to `build/libs`. `runGameTestServer` and `runClientSmoke` install the standalone JAR in isolated run directories. The fixture sources stay outside the distribution.

## Use Rayon from another mod

Publish the matching checkout to your local Maven repository with `./gradlew publishToMavenLocal` or `.\gradlew.bat publishToMavenLocal` on Windows. The coordinate is **`dev.lazurite:rayon-neoforge:1.14.0+1.21.1`**.

```groovy
repositories {
    mavenLocal {
        content { includeModule('dev.lazurite', 'rayon-neoforge') }
    }
    mavenCentral()
}

dependencies {
    implementation 'dev.lazurite:rayon-neoforge:1.14.0+1.21.1'
    jarJar('dev.lazurite:rayon-neoforge:1.14.0+1.21.1') {
        version {
            strictly '[1.14.0+1.21.1]'
            prefer '1.14.0+1.21.1'
        }
    }
}
```

Declare the `rayon` mod ID and your tested version range in `META-INF/neoforge.mods.toml`. Omit the `jarJar` block if your users install Rayon separately. Rayon embeds the Libbulletjme Java binding as its own Jar-in-Jar dependency and extracts the matching native under the game directory.

## Simulation API

- [EntityPhysicsElement](src/main/java/dev/lazurite/rayon/api/EntityPhysicsElement.java) connects vanilla entities to `EntityRigidBody`. Entity types with physics need a body for their current level. A dimension transfer needs a fresh body in the destination space.
- [PhysicsSpaceEvents](src/main/java/dev/lazurite/rayon/api/event/collision/PhysicsSpaceEvents.java), [ElementCollisionEvents](src/main/java/dev/lazurite/rayon/api/event/collision/ElementCollisionEvents.java), [TerrainImpactEvents](src/main/java/dev/lazurite/rayon/api/event/collision/TerrainImpactEvents.java), and [VanillaImpactEvents](src/main/java/dev/lazurite/rayon/api/event/collision/VanillaImpactEvents.java) expose lifecycle, contact, and impact callbacks. [SpringTether](src/main/java/dev/lazurite/rayon/api/SpringTether.java) applies a bounded pulling impulse on the worker.
- [ModelPattern](src/main/java/dev/lazurite/rayon/api/model/ModelPattern.java) represents captured model quads. `MinecraftShape` creates the collision shapes. `ClientModelCapture` captures client ground-item models, and `ModelPatterns` resolves them on the server. Supply a fallback collider while the model data is unavailable.

Use `MinecraftSpace.updateEntityBody` to schedule changes to registered bodies. Physics steps and contact callbacks execute on the simulation worker. Schedule world, entity, and inventory mutation on the owning game thread through the worker's parent executor.

Rayon synchronizes movement, body properties, and authoritative resting poses to tracking clients. `Rayon.serverHasRayon()` reports current channel support. Pair the same build on the server and client. Nearby vanilla entities use bounding-box proxies, and server item models can share one collider per base item type. The normal game thread owns vanilla world and entity state.

## Credits

Rayon is a continuation of the Lazurite team's MIT-licensed library. The NeoForge port used Physics Toys as a reference for server hooks and native packaging. [MIT license](LICENSE) · [Libbulletjme and Bullet notices](src/main/resources/META-INF/LICENSE-Libbulletjme.txt) · [Physics Toys port](https://github.com/Patbox/PhysicsToys/pull/4)
