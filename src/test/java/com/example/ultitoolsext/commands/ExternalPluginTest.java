package com.example.ultitoolsext.commands;

import com.example.ultitoolsext.UltiToolsExtExample;
import com.ultikits.ultitools.api.UltiToolsAPI;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.command.ConsoleCommandSenderMock;
import org.mockbukkit.mockbukkit.command.MessageTarget;

import java.nio.file.Files;

import static com.ultikits.ultitools.testkit.UltiToolsTestAssertions.assertExternalPluginConnected;
import static org.assertj.core.api.Assertions.assertThat;

@UltiToolsTest(externalPlugins = UltiToolsExtExample.class)
class ExternalPluginTest {
    @Test
    void connectsAndRegistersPrimaryCommandAndAlias(ServerMock server) {
        assertExternalPluginConnected(plugin(server));
        var console = (ConsoleCommandSenderMock) server.getConsoleSender();

        assertThat(server.dispatchCommand(console, "ultiext hello")).isTrue();
        assertThat(nextReply(console)).startsWith("Hello Console!");
        assertThat(server.dispatchCommand(console, "uext hello")).isTrue();
        assertThat(nextReply(console)).startsWith("Hello Console!");
    }

    @Test
    void reloadAppliesOverridesBeforeConfirmingToSender(ServerMock server) throws Exception {
        var plugin = plugin(server);
        var console = (ConsoleCommandSenderMock) server.getConsoleSender();
        var overrides = plugin.getDataFolder().toPath().resolve("messages/en.yml");
        Files.writeString(overrides, """
                greet:
                  hello: 'Welcome back, <name>!'
                reload:
                  success: 'New catalogue active.'
                """);
        try {
            assertThat(server.dispatchCommand(console, "ultiext hello")).isTrue();
            assertThat(nextReply(console)).startsWith("Hello Console!");

            assertThat(server.dispatchCommand(console, "ultiext reload")).isTrue();
            assertThat(nextReply(console)).isEqualTo("New catalogue active.");
            assertThat(server.dispatchCommand(console, "ultiext hello")).isTrue();
            assertThat(nextReply(console)).isEqualTo("Welcome back, Console!");
            assertThat(console.nextComponentMessage()).isNull();

            Files.writeString(overrides, "greet.hello: 'Framework reload for <name>.'\n");
            var reloadSender = new ConsoleCommandSenderMock();
            assertThat(server.dispatchCommand(reloadSender, "ul reload")).isTrue();
            assertThat(server.dispatchCommand(console, "ultiext hello")).isTrue();
            assertThat(nextReply(console)).isEqualTo("Framework reload for Console.");
        } finally {
            Files.delete(overrides);
            UltiToolsAPI.reloadMessages(plugin);
        }
    }

    private static UltiToolsExtExample plugin(ServerMock server) {
        return (UltiToolsExtExample) server.getPluginManager().getPlugin("UltiToolsExtExample");
    }

    static String nextReply(MessageTarget target) {
        var message = target.nextComponentMessage();
        assertThat(message).isNotNull();
        return PlainTextComponentSerializer.plainText().serialize(message);
    }
}
