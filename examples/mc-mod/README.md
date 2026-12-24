# LMP MC

Minimal Fabric mod scaffold for rebuilding the Latency Masking Protocol (LMP) Minecraft
integration.

- **Minecraft:** 26.4.1 (Fabric Loader 0.20.1, Fabric API 0.170.0+26.4.1, Loom 1.19.7)
- **Java:** 25
- **Mod id:** `lmp-mc`
- **Package:** `com.mmujtabamain.lmpmc`
- **Entrypoints:** `LmpMc`, `com.mmujtabamain.lmpmc.client.LmpMcClient`
- **Bundled config deps:** Cloth Config (`26.4.173`) + Mod Menu (`22.0.0-rc.3`)

This is scaffolding only. The integration code and tests were intentionally removed and are to
be rebuilt around the native C3 core (`protocol/`); see `WIP.md` in the repository root for the
remaining work.

Build with `./gradlew build` from this directory.
