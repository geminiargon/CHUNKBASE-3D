# SeedMap 2D (Real Cubiomes WASM)

A fast, dark-themed 2D Minecraft Java Edition Seed Map powered by **Cubitect/cubiomes** compiled to WebAssembly via GitHub Actions—giving exact 1:1 biome and structure coordinates matching Chunkbase for any 64-bit seed.

## Zero-Setup Deploy (Live in ~2 Minutes)
1. Create a new public GitHub repository (e.g. `chunkbase-3d`).
2. Unzip and push all files in this folder to `main` (keep `.github/workflows/deploy-pages.yml`).
3. On GitHub, open **Settings → Pages** and set **Source** to **GitHub Actions**.
4. Wait ~2 minutes for the **Build Cubiomes WASM & Deploy Seed Map** workflow to finish—your live URL will appear in the Actions summary!

## Test Against Chunkbase
Open your live site, enter seed `1553598265202482662`, and compare the Overworld biomes, Villages, Ruined Portals, and Spawn point side-by-side with Chunkbase.
