package com.babbaj.pathfinder;

import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import dev.babbaj.pathfinder.NetherPathfinder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public class PathFinderMod implements ClientModInitializer {
    public static final String MODID = "netherpathfinder";
    public static final String NAME = "Nether Pathfinder";

    private static final Logger LOGGER = LoggerFactory.getLogger(NAME);
    public static final Path SEEDS_PATH = FabricLoader.getInstance().getGameDir().resolve("pathfinder_seeds.json");

    public static void writeSeedsToDisk(Map<String, Long> seeds) {
        String json = new GsonBuilder().setPrettyPrinting().create().toJson(seeds);
        try {
            Files.write(SEEDS_PATH, json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            LOGGER.error("Failed to write seeds to {}", SEEDS_PATH, ex);
        }
    }

    private static Optional<Map<String, Long>> readSeedsFromDisk() {
        if (!Files.isReadable(SEEDS_PATH)) return Optional.empty();

        try (Reader reader = Files.newBufferedReader(SEEDS_PATH)) {
            Map<String, Long> seeds = new Gson().fromJson(new JsonReader(reader), new TypeToken<Map<String, Long>>() {}.getType());
            return Optional.ofNullable(seeds).map(HashMap::new);
        } catch (IOException | JsonParseException ex) {
            LOGGER.error("Failed to read seeds from {}", SEEDS_PATH, ex);
            return Optional.empty();
        }
    }

    @Override
    public void onInitializeClient() {
        if (!NetherPathfinder.isThisSystemSupported()) {
            LOGGER.error("This system isn't supported lol");
            return;
        }

        final ExamplePathfinderControl control = new ExamplePathfinderControl(readSeedsFromDisk().orElseGet(HashMap::new));
        final PathManager pathManager = control.getPathManager();
        ClientSendMessageEvents.ALLOW_CHAT.register(control::onChat);
        ClientTickEvents.END_CLIENT_TICK.register(client -> pathManager.tick());
        ClientChunkEvents.CHUNK_LOAD.register(pathManager::onChunkLoad);
        WorldRenderEvents.LAST.register(pathManager::render);
    }
}
