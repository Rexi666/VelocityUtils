package org.rexi.velocityUtils.listeners;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.network.ProtocolState;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.rexi.velocityUtils.managers.ConfigManager;

import java.nio.charset.StandardCharsets;

public class BrandListener {

    private final ConfigManager configManager;
    private final ProxyServer server;

    public BrandListener(ConfigManager configManager, ProxyServer server) {
        this.configManager = configManager;
        this.server = server;
    }

    @Subscribe
    public void onJoin(ServerPostConnectEvent event) {
        if (!configManager.getBoolean("brand.enabled")) return;
        Player player = event.getPlayer();

        String text = configManager.getString("brand.text");

        Component brandText = configManager.legacy(text);

        sendBrand(player, brandText);
    }

    public static void sendBrand(Player player, Component brandText) {
        if (player.getProtocolState() != ProtocolState.PLAY) return;

        String legacy = LegacyComponentSerializer.legacySection().serialize(brandText);

        String brand = legacy + "§r";

        ProtocolVersion version = player.getProtocolVersion();

        ChannelIdentifier channel = MinecraftChannelIdentifier.from("minecraft:brand");

        byte[] bytes = brand.getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        if (version.compareTo(ProtocolVersion.MINECRAFT_1_8) >= 0) {
            // Minecraft string length is an unsigned VarInt.
            int length = bytes.length;
            while (length >= 128) {
                buf.write((length & 127) | 128);
                length >>>= 7;
            }
            buf.write(length);
        }
        buf.writeBytes(bytes);
        player.sendPluginMessage(channel, buf.toByteArray());
    }

    public void sendBrandToAll() {
        if (!configManager.getBoolean("brand.enabled")) return;
        Component brandText = configManager.legacy(configManager.getString("brand.text"));
        for (Player player : server.getAllPlayers()) {
            sendBrand(player, brandText);
        }
    }
}