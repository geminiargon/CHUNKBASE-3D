#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "generator.h"
#include "finders.h"
#include "util.h"

static Generator g_gen;
static SurfaceNoise g_sn;
static int g_mc = MC_NEWEST;
static int g_dim = DIM_OVERWORLD;
static uint64_t g_seed = 0;
static unsigned char g_biome_colors[256][3];
static int g_colors_ready = 0;

static int resolve_mc_version(int code) {
    switch (code) {
        case 18: return MC_1_18;
        case 19: return MC_1_19;
        case 20: return MC_1_20;
        case 21: return MC_1_21_1;
        default: return MC_NEWEST;
    }
}

void cb_init(int version_code, int dim, uint32_t seed_lo, uint32_t seed_hi) {
    if (!g_colors_ready) {
        initBiomeColors(g_biome_colors);
        g_colors_ready = 1;
    }
    g_mc = resolve_mc_version(version_code);
    g_dim = dim;
    g_seed = ((uint64_t)seed_hi << 32) | (uint64_t)seed_lo;
    setupGenerator(&g_gen, g_mc, 0);
    applySeed(&g_gen, g_dim, g_seed);
    initSurfaceNoise(&g_sn, g_dim, g_seed);
}

int cb_render_rgba(int x, int z, int w, int h, int scale, int y_level, int highlight_bid, uint8_t *out_rgba) {
    if (!out_rgba || w <= 0 || h <= 0) return 0;
    if (scale != 1 && scale != 4 && scale != 16 && scale != 64) scale = 4;

    Range r;
    r.scale = scale;
    r.x = x;
    r.z = z;
    r.sx = w;
    r.sz = h;
    r.y = (scale == 1) ? y_level : (y_level / 4);
    r.sy = 1;

    int *ids = allocCache(&g_gen, r);
    if (!ids) return 0;

    int err = genBiomes(&g_gen, ids, r);
    if (err == 0) {
        int total = w * h;
        for (int i = 0; i < total; i++) {
            int bid = ids[i];
            if (bid < 0 || bid >= 256) bid = 0;
            uint8_t cr = g_biome_colors[bid][0];
            uint8_t cg = g_biome_colors[bid][1];
            uint8_t cb = g_biome_colors[bid][2];

            if (highlight_bid >= 0 && bid != highlight_bid) {
                cr = (uint8_t)(cr / 4 + 10);
                cg = (uint8_t)(cg / 4 + 14);
                cb = (uint8_t)(cb / 4 + 22);
            }
            out_rgba[i * 4 + 0] = cr;
            out_rgba[i * 4 + 1] = cg;
            out_rgba[i * 4 + 2] = cb;
            out_rgba[i * 4 + 3] = 255;
        }
    }
    free(ids);
    return err == 0 ? 1 : 0;
}

int cb_get_terrain_3d(int x4, int z4, int w, int h, float *out_y, uint8_t *out_rgba) {
    if (!out_y || !out_rgba || w <= 0 || h <= 0) return 0;
    int total = w * h;
    int *ids = (int *)malloc((size_t)total * sizeof(int));
    if (!ids) return 0;

    int ok = 0;
    if (g_dim == DIM_OVERWORLD) {
        int err = mapApproxHeight(out_y, ids, &g_gen, &g_sn, x4, z4, w, h);
        ok = (err == 0);
    } else {
        Range r = {4, x4, z4, w, h, 16, 1};
        int *cache = allocCache(&g_gen, r);
        if (cache) {
            if (genBiomes(&g_gen, cache, r) == 0) {
                for (int i = 0; i < total; i++) {
                    ids[i] = cache[i];
                    out_y[i] = (g_dim == DIM_END) ? 60.0f : 64.0f;
                }
                ok = 1;
            }
            free(cache);
        }
    }

    if (ok) {
        for (int i = 0; i < total; i++) {
            int bid = ids[i];
            if (bid < 0 || bid >= 256) bid = 0;
            out_rgba[i * 4 + 0] = g_biome_colors[bid][0];
            out_rgba[i * 4 + 1] = g_biome_colors[bid][1];
            out_rgba[i * 4 + 2] = g_biome_colors[bid][2];
            out_rgba[i * 4 + 3] = 255;
        }
    }
    free(ids);
    return ok;
}

int cb_get_biome_at(int x, int y, int z) {
    return getBiomeAt(&g_gen, 1, x, y, z);
}

const char *cb_get_biome_name(int bid) {
    const char *name = biome2str(g_mc, bid);
    return name ? name : "unknown";
}

void cb_get_spawn(int32_t *out_xz) {
    if (!out_xz) return;
    if (g_dim != DIM_OVERWORLD) {
        out_xz[0] = 0;
        out_xz[1] = 0;
        return;
    }
    Pos p = getSpawn(&g_gen);
    out_xz[0] = p.x;
    out_xz[1] = p.z;
}

int cb_get_strongholds(int max_count, int32_t *out_xz) {
    if (!out_xz || max_count <= 0 || g_dim != DIM_OVERWORLD) return 0;
    StrongholdIter sh;
    initFirstStronghold(&sh, g_mc, g_seed);
    int count = 0;
    while (count < max_count && nextStronghold(&sh, &g_gen) > 0) {
        out_xz[count * 2 + 0] = sh.pos.x;
        out_xz[count * 2 + 1] = sh.pos.z;
        count++;
    }
    return count;
}

int cb_is_slime_chunk(int cx, int cz) {
    if (g_dim != DIM_OVERWORLD) return 0;
    return isSlimeChunk(g_seed, cx, cz) ? 1 : 0;
}

int cb_find_structures(int struct_type, int min_bx, int min_bz, int max_bx, int max_bz, int32_t *out_xz, int max_count) {
    if (!out_xz || max_count <= 0) return 0;
    StructureConfig sconf;
    if (!getStructureConfig(struct_type, g_mc, &sconf)) return 0;
    if (sconf.dim != g_dim) return 0;

    int reg_blocks = sconf.regionSize * 16;
    if (reg_blocks <= 0) return 0;

    int min_rx = (min_bx >= 0) ? (min_bx / reg_blocks) : ((min_bx - reg_blocks + 1) / reg_blocks);
    int max_rx = (max_bx >= 0) ? (max_bx / reg_blocks) : ((max_bx - reg_blocks + 1) / reg_blocks);
    int min_rz = (min_bz >= 0) ? (min_bz / reg_blocks) : ((min_bz - reg_blocks + 1) / reg_blocks);
    int max_rz = (max_bz >= 0) ? (max_bz / reg_blocks) : ((max_bz - reg_blocks + 1) / reg_blocks);

    int count = 0;
    for (int rz = min_rz; rz <= max_rz && count < max_count; rz++) {
        for (int rx = min_rx; rx <= max_rx && count < max_count; rx++) {
            Pos p;
            if (!getStructurePos(struct_type, g_mc, g_seed, rx, rz, &p)) continue;
            if (p.x < min_bx || p.x > max_bx || p.z < min_bz || p.z > max_bz) continue;
            if (!isViableStructurePos(struct_type, &g_gen, p.x, p.z, 0)) continue;
            out_xz[count * 2 + 0] = p.x;
            out_xz[count * 2 + 1] = p.z;
            count++;
        }
    }
    return count;
}
