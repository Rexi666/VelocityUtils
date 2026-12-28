package org.rexi.velocityUtils.listeners;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import org.rexi.velocityUtils.utils.CommandAuth;
import org.rexi.velocityUtils.managers.ConfigManager;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class ServerExecuteListener {
    public static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.from(CommandAuth.CHANNEL);
    public enum Result {
        SENT, QUEUED, BAD_SECRET, DISABLED, INVALID_COMMAND, FULL, NO_SESSION, REJECTED_HELLO, CLOCK_SKEW, SEND_FAILED
    }
    private record Route(ServerConnection connection, UUID session) {}
    private final Map<UUID, Route> routes = new HashMap<>();
    private record Failure(ServerConnection connection, Result reason) {}
    private final Map<UUID, Failure> rejected = new HashMap<>();
    private final Map<String, ArrayDeque<String>> pending = new HashMap<>();
    private final ConfigManager config;
    private final Logger logger;
    private long sequence;

    public ServerExecuteListener(ConfigManager config, Logger logger) {
        this.config = config;
        this.logger = logger;
    }

    @Subscribe
    public synchronized void onMessage(PluginMessageEvent event) {
        if (!CHANNEL.equals(event.getIdentifier())) return;
        // Never forward this internal channel to either side.
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (!(event.getSource() instanceof ServerConnection connection)) return;
        CommandAuth auth = config.getCommandAuth();
        if (auth == null) return;
        Player carrier = connection.getPlayer();
        if (carrier.getCurrentServer().orElse(null) != connection) return;
        byte[] greeting = event.getData();
        UUID session = auth.readHello(greeting);
        if (session == null) {
            Result reason = auth.hasClockSkew(greeting) ? Result.CLOCK_SKEW : Result.REJECTED_HELLO;
            Failure previous = rejected.put(carrier.getUniqueId(), new Failure(connection, reason));
            if (previous == null || previous.connection() != connection || previous.reason() != reason) {
                logger.warn("[VelocityUtils] serverexecute: {} from {}", reason, connection.getServerInfo().getName());
            }
            return;
        }
        rejected.remove(carrier.getUniqueId());
        if (!transmit(connection, auth.acknowledgement(session))) return;
        Route route = new Route(connection, session);
        routes.put(carrier.getUniqueId(), route);
        String name = connection.getServerInfo().getName();
        ArrayDeque<String> queue = pending.get(name);
        if (queue == null || !config.getBoolean("serverexecute.enabled")) return;
        while (!queue.isEmpty()) {
            if (!send(route, auth, queue.peekFirst())) {
                logger.warn("[VelocityUtils] Could not send queued command to {}", name);
                return;
            }
            queue.removeFirst();
        }
        pending.remove(name);
    }

    @Subscribe
    public synchronized void onDisconnect(DisconnectEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        Failure failed = rejected.get(id);
        if (failed != null && failed.connection().getPlayer() == event.getPlayer()) rejected.remove(id);
        Route route = routes.get(id);
        if (route != null && route.connection().getPlayer() == event.getPlayer()) routes.remove(id);
    }

    public synchronized Result submit(RegisteredServer target, String command) {
        CommandAuth auth = config.getCommandAuth();
        if (auth == null) return Result.BAD_SECRET;
        if (!config.getBoolean("serverexecute.enabled")) return Result.DISABLED;
        if (!CommandAuth.validCommand(command)) return Result.INVALID_COMMAND;
        String name = target.getServerInfo().getName();
        if (target.getPlayersConnected().isEmpty()) {
            ArrayDeque<String> queue = pending.computeIfAbsent(name, ignored -> new ArrayDeque<>());
            if (queue.size() >= 256) return Result.FULL;
            queue.addLast(command);
            return Result.QUEUED;
        }
        ServerConnection candidate = null;
        Result failure = Result.NO_SESSION;
        for (Player player : target.getPlayersConnected()) {
            ServerConnection current = player.getCurrentServer().orElse(null);
            if (current == null || !name.equals(current.getServerInfo().getName())) continue;
            Route route = routes.get(player.getUniqueId());
            if (route != null && current == route.connection()) {
                return send(route, auth, command) ? Result.SENT : Result.SEND_FAILED;
            }
            Failure rejectedHello = rejected.get(player.getUniqueId());
            if (rejectedHello != null && rejectedHello.connection() == current) failure = rejectedHello.reason();
            if (candidate == null) candidate = current;
        }
        // Request a new signed greeting, never replay a failed administrative command.
        if (candidate != null && !transmit(candidate, auth.probe())) return Result.SEND_FAILED;
        return failure;
    }

    private boolean transmit(ServerConnection connection, byte[] packet) {
        try {
            return connection.sendPluginMessage(CHANNEL, packet);
        } catch (IllegalStateException disconnected) {
            return false;
        }
    }

    private boolean send(Route route, CommandAuth auth, String command) {
        byte[] data = auth.command(route.session(), ++sequence, command);
        return transmit(route.connection(), data);
    }
}
