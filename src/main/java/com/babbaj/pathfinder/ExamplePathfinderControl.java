package com.babbaj.pathfinder;

import com.google.common.base.Strings;
import com.google.common.collect.ImmutableMap;
import joptsimple.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.text.Text;
import net.minecraft.util.Pair;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;

public class ExamplePathfinderControl {

    private static final long DEFAULT_SEED = 146008555100680L; // 2b2t (1.12.2 era)
    private final Map<String, Long> seeds;
    private final PathManager pathManager = new PathManager();

    private final Map<String, Function<OptionParser, ICommand>> commands = ImmutableMap.<String, Function<OptionParser, ICommand>>builder()
        .put("help", Help::new)
        .put("pathfind", PathFind::new)
        .put("thisway", Thisway::new)
        .put("addseed", AddSeed::new)
        .put("cancel", Cancel::new)
        .put("reset", Reset::new)
        .build();

    public ExamplePathfinderControl(Map<String, Long> seeds) {
        this.seeds = seeds;
        this.seeds.putIfAbsent("connect.2b2t.org", DEFAULT_SEED);
        this.seeds.putIfAbsent("2b2t.org", DEFAULT_SEED);
    }

    // TODO: add description function
    interface ICommand extends BiConsumer<List<String>, OptionSet> {
        @Override
        void accept(List<String> args, OptionSet options);

        String description();
        List<String> usage();
        default List<String> optionHelp() { return Collections.emptyList(); };
    }

    private long getSeedFomOption(String arg) {
        try {
            return Long.parseLong(arg);
        } catch (NumberFormatException ex) {
            Long seed = seeds.get(arg);
            if (seed != null) {
                return seed;
            } else {
                throw new IllegalArgumentException("No server with name " + arg);
            }
        }
    }

    // might want this to only return ip
    private static String getServerName() {
        return Optional.ofNullable(MinecraftClient.getInstance().getCurrentServerEntry())
            .map(server -> !Strings.isNullOrEmpty(server.address) ? server.address : server.name)
            .filter(str -> !str.isEmpty())
            .orElse("localhost");
            //.orElseThrow(() -> new IllegalStateException("Failed to get ip or server name"));
    }

    private int parseCoord(String arg, int player) throws NumberFormatException {
        if (arg.startsWith("~")) {
            return arg.length() == 1 ? player : (player + Integer.parseInt(arg.substring(1)));
        } else {
            return Integer.parseInt(arg);
        }
    }

    private BlockPos parsePosition(String x, String y, String z) {
        final BlockPos player = MinecraftClient.getInstance().player.getBlockPos();
        return new BlockPos(parseCoord(x, player.getX()), parseCoord(y, player.getY()), parseCoord(z, player.getZ()));
    }

    private Pair<BlockPos, BlockPos> parseCoords(List<String> args) throws IllegalArgumentException {
        if (args.size() == 6) {
            return new Pair<>(
                parsePosition(args.get(0), args.get(1), args.get(2)),
                parsePosition(args.get(3), args.get(4), args.get(5))
            );
        } else if (args.size() == 3) {
            return new Pair<>(
                MinecraftClient.getInstance().player.getBlockPos(),
                parsePosition(args.get(0), args.get(1), args.get(2))
            );
        } else {
            throw new IllegalArgumentException("Invalid number of arguments(" + args.size() + "), expected 3 or 6");
        }
    }

    static void sendMessage(String str) {
        MinecraftClient.getInstance().inGameHud.getChatHud().addMessage(Text.literal(str));
    }

    static void checkY(int y) {
        if (y <= 0 || y >= PathfinderContext.NETHER_HEIGHT) {
            throw new IllegalArgumentException("Y level not in valid range");
        }
    }

    private static void acceptPathfindFlags(OptionParser parser) {
        parser.accepts("seed").withRequiredArg();
        parser.accepts("noraytrace");
    }

    private static List<String> pathfindHelp() {
        return Arrays.asList(
                "--seed <seed>",
                "--noraytrace  do not simplify the result of the pathfinder"
        );
    }

    private long getSeed(OptionSet options) {
        final long seed;
        if (options.has("seed")) {
           return getSeedFomOption((String) options.valueOf("seed"));
        } else {
            final String ip = getServerName();
            final Long seedObj = seeds.get(ip);
            if (seedObj != null) {
                return seedObj;
            } else {
                sendMessage("No seed for server \"" + ip + "\", defaulting to 2b2t");
                return DEFAULT_SEED;
            }
        }
    }

    private void startPathFinder(final OptionSet options, final BlockPos startIn, final BlockPos end) {
        checkY(startIn.getY());
        checkY(end.getY());
        final long seed = getSeed(options);

        if (this.pathManager.isComputing()) {
            sendMessage("Canceled existing path finder");
        }
        this.pathManager.start(seed, startIn, end, !options.has("noraytrace"));
    }

    private class PathFind implements ICommand {
        PathFind(OptionParser parser) {
            acceptPathfindFlags(parser);
        }

        @Override
        public String description() {
            return "Run the pathfinder (prepend '~' for relative coords)";
        }

        @Override
        public List<String> usage() {
            return Arrays.asList(
                    "<x> <y> <z> <x> <y> <z>",
                    "<x> <y> <z>"
            );
        }

        @Override
        public List<String> optionHelp() {
            return pathfindHelp();
        }

        @Override
        public void accept(List<String> args, OptionSet options) {
            Pair<BlockPos, BlockPos> coords = parseCoords(args);

            final BlockPos a = coords.getLeft();
            final BlockPos b = coords.getRight();
            startPathFinder(options, a, b);
        }
    }

    private class Thisway implements ICommand {
        public Thisway(OptionParser parser) {
            acceptPathfindFlags(parser);
        }
        @Override
        public void accept(List<String> args, OptionSet options) {
            if (args.size() != 1) {
                throw new IllegalArgumentException("Expected 1 argument");
            }
            int distance = Integer.parseInt(args.get(0));
            Entity player = MinecraftClient.getInstance().player;

            float theta = (float) Math.toRadians(player.getYaw());
            double x = player.getX() - MathHelper.sin(theta) * distance;
            double z = player.getZ() + MathHelper.cos(theta) * distance;
            startPathFinder(options, player.getBlockPos(), BlockPos.ofFloored(x, 64, z));
        }

        @Override
        public String description() {
            return "Pathfind n blocks in the current direction";
        }

        @Override
        public List<String> usage() {
            return Collections.singletonList("<distance>");
        }
        @Override
        public List<String> optionHelp() {
            return pathfindHelp();
        }
    }

    private class Help implements ICommand {
        public Help(OptionParser parser) {}

        @Override
        public String description() {
            return "Print this message";
        }

        @Override
        public List<String> usage() {
            return Collections.emptyList();
        }

        @Override
        public void accept(List<String> strings, OptionSet optionSet) {
            printHelp();
        }
    }

    private class AddSeed implements ICommand {
        private final OptionSpec<String> ipOption;
        public AddSeed(OptionParser parser) {
            this.ipOption = parser.accepts("ip").withRequiredArg();
        }

        @Override
        public String description() {
            return "Set the seed for the current server";
        }

        @Override
        public List<String> usage() {
            return Collections.singletonList("<seed>");
        }

        @Override
        public List<String> optionHelp() {
            return Arrays.asList(
                "--ip <String>"
            );
        }

        @Override
        public void accept(List<String> args, OptionSet options) {
            if (args.size() != 1) throw new IllegalArgumentException("Expected 1 argument");
            final long seed = Long.parseLong(args.get(0));
            final String ip;
            if (options.has(ipOption)) {
                ip = options.valueOf(ipOption);
            } else {
                ip = getServerName();
            }
            seeds.put(ip, seed);
            sendMessage("Set seed for " + ip);
            PathFinderMod.writeSeedsToDisk(seeds);
        }
    }

    private class Cancel implements ICommand {
        public Cancel(OptionParser parser) {}

        @Override
        public String description() {
            return "Stop calculating and rerouting the path";
        }

        @Override
        public List<String> usage() {
            return Collections.emptyList();
        }

        @Override
        public void accept(List<String> args, OptionSet options) {
            if (pathManager.cancel()) {
                sendMessage("Canceled pathfinder");
            } else {
                sendMessage("No pathfinder running");
            }
        }
    }

    private class Reset implements ICommand {
        public Reset(OptionParser parser) {}

        @Override
        public String description() {
            return "Stop rendering the path";
        }

        @Override
        public List<String> usage() {
            return Collections.emptyList();
        }

        @Override
        public void accept(List<String> args, OptionSet options) {
            pathManager.reset();
        }
    }

    void printHelp() {
        sendMessage("Commands:");
        commands.forEach((cmd, fn) -> {
            final OptionParser parser = new OptionParser();
            final ICommand icmd = fn.apply(parser);
            sendMessage(cmd + ": " + icmd.description());
            for (String usage : icmd.usage()) {
                sendMessage(";" + cmd + " " + usage);
            }
            for (String line : icmd.optionHelp()) {
                sendMessage(line);
            }
            sendMessage("");
        });
    }

    /**
     * @return false to stop the message from being sent to the server
     */
    public boolean onChat(String msg) {
        if (msg.startsWith(";")) { // TODO customizable char
            // the chat screen already adds the message to the sent history
            if (msg.length() > 1) {
                final String cmd = msg.substring(1);
                final String[] args0 = cmd.split(" +");

                if (args0.length > 0) {
                    Function<OptionParser, ICommand> command = commands.get(args0[0].toLowerCase());
                    if (command != null) {
                        final String[] args = Arrays.copyOfRange(args0, 1, args0.length);
                        final OptionParser parser = new OptionParser();
                        parser.allowsUnrecognizedOptions();
                        try {
                            final ICommand consumer = command.apply(parser);
                            final OptionSet opts = parser.parse(args);
                            consumer.accept((List<String>) opts.nonOptionArguments(), opts);
                        } catch (Exception ex) {
                            // input error
                            sendMessage(ex.toString());
                            // print stacktrace in case it's a bug
                            ex.printStackTrace();
                        }
                    } else {
                        sendMessage("Invalid command");
                    }
                }
            } else {
                printHelp();
            }
            return false;
        }
        return true;
    }

    public PathManager getPathManager() {
        return this.pathManager;
    }
}
