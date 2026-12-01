package dev.chunkbase3d;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

public final class ChunkApiPlugin extends JavaPlugin {
    private HttpServer server;

    @Override
    public void onEnable() {
        int port = 8085;
        try {
            server = HttpServer.create(new InetSocketAddress(port), 0);
            server.createContext("/api/area", this::handleAreaRequest);
            server.setExecutor(Executors.newFixedThreadPool(4));
            server.start();
            getLogger().info("ChunkBase3D API listening on http://localhost:" + port + "/api/area");
        } catch (IOException e) {
            getLogger().severe("Failed to start HTTP server: " + e.getMessage());
        }
    }

    @Override
    public void onDisable() {
        if (server != null) server.stop(0);
    }

    private void handleAreaRequest(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");

        Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
        long seed = parseLong(q.getOrDefault("seed", "8492014763"), 8492014763L);
        int cx = parseInt(q.getOrDefault("cx", "0"), 0);
        int cz = parseInt(q.getOrDefault("cz", "0"), 0);
        int radius = Math.max(1, Math.min(2, parseInt(q.getOrDefault("radius", "1"), 1)));
        int minY = parseInt(q.getOrDefault("minY", "52"), 52);
        int maxY = parseInt(q.getOrDefault("maxY", "92"), 92);

        try {
            String json = extractAreaJson(seed, cx, cz, radius, minY, maxY).join();
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        } catch (Exception err) {
            byte[] bytes = ("{\"error\":\"" + err.getMessage() + "\"}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(500, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private CompletableFuture<String> extractAreaJson(long seed, int centerCX, int centerCZ, int radius, int minY, int maxY) {
        CompletableFuture<String> result = new CompletableFuture<>();
        Bukkit.getScheduler().runTask(this, () -> {
            String worldName = "cb3d_" + Long.toUnsignedString(seed);
            World world = Bukkit.getWorld(worldName);
            if (world == null) {
                world = new WorldCreator(worldName).seed(seed).createWorld();
            }
            if (world == null) {
                result.completeExceptionally(new IllegalStateException("Could not create world"));
                return;
            }

            List<CompletableFuture<Chunk>> futures = new ArrayList<>();
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    futures.add(world.getChunkAtAsync(centerCX + dx, centerCZ + dz, true));
                }
            }

            World finalWorld = world;
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).thenRun(() -> {
                Bukkit.getScheduler().runTask(this, () -> {
                    int sizeX = (radius * 2 + 1) * 16;
                    int sizeZ = (radius * 2 + 1) * 16;
                    int sizeY = maxY - minY;
                    int originX = (centerCX - radius) * 16;
                    int originZ = (centerCZ - radius) * 16;

                    Map<String, Integer> paletteIndex = new LinkedHashMap<>();
                    List<String> palette = new ArrayList<>();
                    paletteIndex.put("air", 0);
                    palette.add("air");

                    int[] blocks = new int[sizeX * sizeY * sizeZ];
                    boolean hasLava = false;
                    boolean hasFurnace = false;
                    int[] bsCoords = null;
                    StringBuilder chestsJson = new StringBuilder("[");
                    int chestCount = 0;

                    for (int y = 0; y < sizeY; y++) {
                        int wy = minY + y;
                        for (int z = 0; z < sizeZ; z++) {
                            int wz = originZ + z;
                            for (int x = 0; x < sizeX; x++) {
                                int wx = originX + x;
                                Block b = finalWorld.getBlockAt(wx, wy, wz);
                                Material m = b.getType();
                                if (m.isAir()) continue;

                                String name = m.getKey().getKey();
                                if (m == Material.LAVA) { hasLava = true; bsCoords = new int[]{wx, wy, wz}; }
                                if (m == Material.FURNACE || m == Material.BLAST_FURNACE) hasFurnace = true;

                                int pIdx = paletteIndex.computeIfAbsent(name, k -> {
                                    palette.add(k);
                                    return palette.size() - 1;
                                });
                                blocks[(y * sizeZ + z) * sizeX + x] = pIdx;

                                if (m == Material.CHEST) {
                                    BlockState bs = b.getState();
                                    if (bs instanceof Chest chest) {
                                        if (chestCount++ > 0) chestsJson.append(",");
                                        chestsJson.append("{\"name\":\"Chest (").append(wx).append(",").append(wy).append(",").append(wz).append(")\",\"items\":[");
                                        int itemIdx = 0;
                                        for (ItemStack stack : chest.getBlockInventory().getContents()) {
                                            if (stack == null || stack.getType().isAir()) continue;
                                            if (itemIdx++ > 0) chestsJson.append(",");
                                            chestsJson.append("{\"name\":\"").append(stack.getType().name()).append("\",\"count\":").append(stack.getAmount()).append(",\"rarity\":\"common\"}");
                                        }
                                        chestsJson.append("]}");
                                    }
                                }
                            }
                        }
                    }
                    chestsJson.append("]");

                    boolean hasBlacksmith = hasLava && hasFurnace;
                    String biome = finalWorld.getBiome(originX + sizeX / 2, minY + 12, originZ + sizeZ / 2).getKey().getKey();

                    StringBuilder sb = new StringBuilder(blocks.length * 2 + 512);
                    sb.append("{\"seed\":\"").append(seed).append("\",");
                    sb.append("\"biome\":\"").append(biome).append("\",");
                    sb.append("\"origin\":[").append(originX).append(",").append(minY).append(",").append(originZ).append("],");
                    sb.append("\"size\":[").append(sizeX).append(",").append(sizeY).append(",").append(sizeZ).append("],");
                    sb.append("\"hasBlacksmith\":").append(hasBlacksmith).append(",");
                    if (hasBlacksmith && bsCoords != null) {
                        sb.append("\"blacksmithCoords\":[").append(bsCoords[0]).append(",").append(bsCoords[1]).append(",").append(bsCoords[2]).append("],");
                    }
                    sb.append("\"houses\":1,\"chests\":").append(chestsJson).append(",\"palette\":[");
                    for (int i = 0; i < palette.size(); i++) {
                        if (i > 0) sb.append(",");
                        sb.append("\"").append(palette.get(i)).append("\"");
                    }
                    sb.append("],\"blocks\":[");
                    for (int i = 0; i < blocks.length; i++) {
                        if (i > 0) sb.append(",");
                        sb.append(blocks[i]);
                    }
                    sb.append("]}");
                    result.complete(sb.toString());
                });
            });
        });
        return result;
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2) {
                map.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
            }
        }
        return map;
    }

    private static long parseLong(String s, long def) { try { return Long.parseLong(s); } catch (Exception e) { return def; } }
    private static int parseInt(String s, int def) { try { return Integer.parseInt(s); } catch (Exception e) { return def; } }
}
