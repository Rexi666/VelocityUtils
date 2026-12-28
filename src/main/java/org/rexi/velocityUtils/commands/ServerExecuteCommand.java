package org.rexi.velocityUtils.commands;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import org.rexi.velocityUtils.managers.ConfigManager;
import org.rexi.velocityUtils.VelocityUtils;
import org.rexi.velocityUtils.managers.PluginMessageManager;

import com.velocitypowered.api.proxy.ConsoleCommandSource;
import org.rexi.velocityUtils.listeners.ServerExecuteListener.Result;
import net.kyori.adventure.text.Component;
import java.util.Arrays;
import java.util.Optional;

public class ServerExecuteCommand implements SimpleCommand {

    private final ConfigManager configManager;
    private final ProxyServer server;
    private final VelocityUtils plugin;
    private final PluginMessageManager pluginMessageManager;

    public ServerExecuteCommand(ConfigManager configManager, ProxyServer server, VelocityUtils plugin, PluginMessageManager pluginMessageManager) {
        this.configManager = configManager;
        this.server = server;
        this.plugin = plugin;
        this.pluginMessageManager = pluginMessageManager;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        if (!(source instanceof ConsoleCommandSource)
                && (!(source instanceof Player player) || !player.hasPermission("velocityutils.serverexecute"))) {
            source.sendMessage(configManager.getMessage("no_permission"));
            return;
        }

        if (source instanceof Player p && plugin.isPlayerInDisabledServer(p)) {
            source.sendMessage(configManager.getMessage("disabled_features_servers"));
            return;
        }

        if (args.length < 2) {
            source.sendMessage(configManager.getMessage("serverexecute_usage"));
            return;
        }

        String serverName = args[0];
        String command = String.join(" ", Arrays.copyOfRange(args, 1, args.length));

        Optional<RegisteredServer> optServer = server.getServer(serverName);

        if (optServer.isEmpty()) {
            source.sendMessage(configManager.getMessage("serverexecute_server_not_found",
                    "{server}", serverName));
            return;
        }

        RegisteredServer server = optServer.get();

        Result result = pluginMessageManager.commandRelay.submit(server, command);
        if (result != Result.SENT && result != Result.QUEUED) {
            String detail = switch (result) {
                case BAD_SECRET -> "Velocity: invalid serverexecute.secret. Copy the generated 44-character Base64 value.";
                case DISABLED -> "Velocity: serverexecute.enabled is false or unavailable.";
                case INVALID_COMMAND -> "Invalid command. Check length and control characters.";
                case FULL -> "Queue full (256 commands).";
                case NO_SESSION -> "No signed greeting yet. Check VelocityUtilsLink, wait a moment and retry.";
                case REJECTED_HELLO -> "Invalid signature or format. Check serverexecute.secret and plugin versions.";
                case CLOCK_SKEW -> "Signature OK, timestamp outside 30 s. Synchronize proxy and backend clocks.";
                case SEND_FAILED -> "Could not write to the backend connection.";
                default -> throw new IllegalStateException("Unexpected result: " + result);
            };
            source.sendMessage(configManager.getMessage("serverexecute_error")
                    .append(Component.text(" [" + server.getServerInfo().getName() + "] " + detail)));
            return;
        }
        if (result == Result.QUEUED) {
            source.sendMessage(configManager.getMessage("serverexecute_queued",
                    "{server}", serverName));
            return;
        }

        source.sendMessage(configManager.getMessage("serverexecute_sent",
                "{server}", serverName,
                "{command}", command));
    }
}
