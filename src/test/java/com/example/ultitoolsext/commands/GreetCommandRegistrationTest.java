package com.example.ultitoolsext.commands;

import com.example.ultitoolsext.UltiToolsExtExample;
import com.example.ultitoolsext.data.VisitorRecord;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ultikits.ultitools.UltiTools;
import com.ultikits.ultitools.api.ExternalPluginAdapter;
import com.ultikits.ultitools.context.SimpleContainer; // @ApiStatus.Internal: not external plugin API; do not copy into real plugins.
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.manager.CommandManager;
import com.ultikits.ultitools.manager.DependenceManagers; // @ApiStatus.Internal: not external plugin API; do not copy into real plugins.
import com.ultikits.ultitools.manager.ListenerManager;
import com.ultikits.ultitools.scheduling.Scheduler;
import com.ultikits.ultitools.scheduling.TaskContext;
import com.ultikits.ultitools.scheduling.internal.FrameworkScheduling; // @ApiStatus.Internal: not external plugin API; do not copy into real plugins.
import com.ultikits.ultitools.text.MessageKey;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.ultitools.text.internal.ConfiguredLocaleResolver; // @ApiStatus.Internal: not external plugin API; do not copy into real plugins.
import com.ultikits.ultitools.text.internal.TextEngine; // @ApiStatus.Internal: not external plugin API; do not copy into real plugins.
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager;
import io.papermc.paper.plugin.lifecycle.event.handler.LifecycleEventHandler;
import io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.command.CommandSender;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.command.ConsoleCommandSenderMock;
import org.mockito.MockedStatic;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.logging.Logger;

import static com.example.ultitoolsext.commands.ExternalPluginTest.nextReply;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class GreetCommandRegistrationTest {
    @TempDir Path directory;

    @Test
    void aRootFirstConnectedAfterInitialEventWaitsForAnotherEvent() throws Exception {
        try (ExternalCommands harness = new ExternalCommands(directory)) {
            harness.commands.unregisterAllExternal(harness.adapter.getPluginName());
            harness.deliverCommands();
            harness.commands.registerAllExternal(harness.adapter);
            var console = harness.console();
            assertThrows(CommandSyntaxException.class, () -> harness.execute(console, "ultiext hello"));
            assertThat(console.nextComponentMessage()).isNull();
            harness.deliverCommands();
            harness.execute(console, "ultiext hello");
            assertThat(nextReply(console)).isEqualTo("Hello Console! This message is from an external plugin using UltiTools-API.");
        }
    }

    @Test
    void deliversScannedCommandAndAliasOnCommandsEventAndUnbindsBoth() throws Exception {
        try (ExternalCommands harness = new ExternalCommands(directory)) {
            var console = harness.console();
            assertThrows(CommandSyntaxException.class, () -> harness.execute(console, "ultiext info"));
            harness.deliverCommands();
            assertThat(harness.aliases).containsExactly("uext");
            assertThat(harness.description).isEqualTo("External plugin example command");
            harness.execute(console, "ultiext info");
            assertThat(nextReply(console)).isEqualTo("UltiTools External Example v1.0.0 - verifying @Service injection works!");
            harness.execute(console, "uext hello");
            assertThat(nextReply(console)).isEqualTo("Hello Console! This message is from an external plugin using UltiTools-API.");

            harness.deliverCommands();
            harness.execute(console, "uext hello");
            assertThat(nextReply(console)).isEqualTo("Hello Console! This message is from an external plugin using UltiTools-API.");

            var consoleSource = ExternalCommands.source(console);
            assertThat(harness.dispatcher.getRoot().getChild("ultiext").canUse(consoleSource)).isTrue();
            harness.commands.unregisterAllExternal(harness.adapter.getPluginName());
            for (String label : List.of("ultiext", "uext")) {
                assertThat(harness.dispatcher.getRoot().getChild(label).canUse(consoleSource)).isFalse();
                assertThrows(CommandSyntaxException.class, () -> harness.execute(console, label + " hello"));
            }
            assertThat(console.nextComponentMessage()).isNull();
            harness.deliverCommands();
            assertThat(harness.dispatcher.getRoot().getChildren()).isEmpty();
        }
    }
}

/** 只替代 Paper 的事件投递和 registrar；实际命令树由框架编译与执行。 */
final class ExternalCommands implements AutoCloseable {
    interface PluginLifecycle extends LifecycleEventManager<Plugin> { }
    interface CommandsEvent extends ReloadableRegistrarEvent<Commands> { }

    final ServerMock server = MockBukkit.mock();
    final MockedStatic<UltiTools> frameworkSingleton = mockStatic(UltiTools.class);
    // SimpleContainer is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
    final SimpleContainer context = new SimpleContainer();
    final UltiToolsExtExample plugin = mock(UltiToolsExtExample.class);
    final UltiTools framework = mock(UltiTools.class);
    final Scheduler scheduler = mock(Scheduler.class);
    final ListenerManager listeners = new ListenerManager();
    final CommandManager commands = new CommandManager();
    // TextEngine is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
    final TextEngine texts;
    final ExternalPluginAdapter adapter;
    final DataOperator<VisitorRecord> data;
    private LifecycleEventHandler<ReloadableRegistrarEvent<Commands>> callback;
    CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
    List<String> aliases;
    String description;

    // Only this fixture controls the timing of individual Paper commands events and injects a fake store.
    // ExternalPluginTest covers normal connect; UAT-CHECKLIST.md covers first startup and data-pack reload on Paper.
    @SuppressWarnings("unchecked")
    ExternalCommands(Path directory) throws Exception {
        Logger logger = Logger.getLogger("external-example-test");
        // ConfiguredLocaleResolver is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
        var locales = new ConfiguredLocaleResolver(() -> "auto", () -> "en", logger);
        // TextEngine is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
        texts = new TextEngine(locales, logger, codeSource(UltiTools.class), directory);
        try {
            frameworkSingleton.when(UltiTools::getInstance).thenReturn(framework);
            when(framework.isEnabled()).thenReturn(true);
            when(framework.getServer()).thenReturn(server);
            when(framework.getPluginLoader()).thenReturn(MockBukkit.createMockPlugin().getPluginLoader());
            // DependenceManagers is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            var dependencies = mock(DependenceManagers.class);
            // SimpleContainer is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            var root = mock(SimpleContainer.class);
            // These DependenceManagers stubs use framework internals (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            when(framework.getDependenceManagers()).thenReturn(dependencies);
            when(dependencies.getContext()).thenReturn(root);
            // TextEngine is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            var messages = texts.messagesFor(MessageKey.FRAMEWORK_NAMESPACE);
            // SimpleContainer is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            when(root.getBean(Messages.class)).thenReturn(messages);

            var global = mock(TaskContext.class);
            when(scheduler.global()).thenReturn(global);
            when(global.isCurrentThread()).thenReturn(true);
            // FrameworkScheduling is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            FrameworkScheduling.install(scheduler);

            var lifecycle = mock(PluginLifecycle.class);
            when(framework.getLifecycleManager()).thenReturn(lifecycle);
            doAnswer(call -> {
                callback = call.getArgument(1);
                return null;
            }).when(lifecycle).registerEventHandler(eq(LifecycleEvents.COMMANDS), any());

            try (var descriptor = UltiToolsExtExample.class.getResourceAsStream("/plugin.yml")) {
                var description = new PluginDescriptionFile(descriptor);
                when(plugin.getName()).thenReturn(description.getName());
                when(plugin.getDescription()).thenReturn(description);
            }
            when(plugin.getDataFolder()).thenReturn(directory.toFile());
            data = mock(DataOperator.class);
            when(plugin.getVisitorData()).thenReturn(data);
            adapter = new ExternalPluginAdapter(plugin);

            // Surefire 默认先看到测试目录；扫描插件 JAR 在生产环境看到的主代码。
            // SimpleContainer is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            context.setClassLoader(new ClassLoader(adapter.getPluginClassLoader()) {
                @Override public URL getResource(String name) {
                    try {
                        URL url = new URL(codeSource(GreetCommand.class), name);
                        return new File(url.toURI()).exists() ? url : super.getResource(name);
                    } catch (java.net.MalformedURLException | URISyntaxException error) {
                        throw new IllegalStateException(error);
                    }
                }
            });
            // These SimpleContainer registrations use framework internals (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            context.registerType(UltiToolsExtExample.class, plugin);
            context.registerType(JavaPlugin.class, plugin);
            // TextEngine is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            var prepared = texts.prepareExternal(plugin.getName(), messageJar(directory).toUri().toURL(),
                    directory.resolve("messages"));
            assertThat(prepared).as("识别样例 JAR 中的消息目录").isNotNull();
            // TextEngine is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            texts.publishExternal(prepared);
            // SimpleContainer and TextEngine are framework internals (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            context.registerType(Messages.class, texts.messagesFor(MessageKey.namespaceFor(plugin.getName())));
            // This SimpleContainer setup uses framework internals (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            context.scanComponents(adapter.getScanPackage());
            context.refresh();
            adapter.setContext(context);
            commands.registerAllExternal(adapter);
        } catch (Exception | Error failure) {
            close();
            throw failure;
        }
    }

    @SuppressWarnings("unchecked")
    void deliverCommands() {
        dispatcher = new CommandDispatcher<>();
        Commands registrar = mock(Commands.class);
        when(registrar.register(any(LiteralCommandNode.class), anyString(), anyCollection())).thenAnswer(call -> {
            LiteralCommandNode<CommandSourceStack> root = call.getArgument(0);
            description = call.getArgument(1);
            aliases = List.copyOf(call.<Collection<String>>getArgument(2));
            dispatcher.getRoot().addChild(root);
            // This copy is a fake registrar detail; Paper decides the actual alias node shape.
            for (String alias : aliases) {
                var copy = new LiteralCommandNode<>(alias, root.getCommand(), root.getRequirement(),
                        root.getRedirect(), root.getRedirectModifier(), root.isFork());
                root.getChildren().forEach(copy::addChild);
                dispatcher.getRoot().addChild(copy);
            }
            var labels = new HashSet<>(aliases);
            labels.add(root.getName());
            return labels;
        });
        CommandsEvent event = mock(CommandsEvent.class);
        when(event.registrar()).thenReturn(registrar);
        assertThat(callback).as("命令引擎安装 Paper 生命周期回调").isNotNull();
        callback.run(event);
    }

    static CommandSourceStack source(CommandSender sender) {
        var source = mock(CommandSourceStack.class);
        when(source.getSender()).thenReturn(sender);
        return source;
    }

    int execute(CommandSender sender, String input) throws CommandSyntaxException {
        return dispatcher.execute(input, source(sender));
    }

    ConsoleCommandSenderMock console() {
        return (ConsoleCommandSenderMock) server.getConsoleSender();
    }

    static Path pluginClasses() throws URISyntaxException {
        return Path.of(codeSource(GreetCommand.class).toURI());
    }

    // 外部消息加载器要求 JAR，不能直接从 Surefire 的 classes 目录读取。
    private static Path messageJar(Path directory) throws IOException, URISyntaxException {
        Path jar = Files.createTempFile(directory, "sample-catalogue-", ".jar");
        Path classes = pluginClasses();
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String entry : List.of("plugin.yml", "messages/en.yml", "messages/zh.yml")) {
                out.putNextEntry(new JarEntry(entry));
                Files.copy(classes.resolve(entry), out);
                out.closeEntry();
            }
        }
        return jar;
    }

    private static URL codeSource(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    @Override public void close() {
        try {
            // 监听器由模拟的框架实例持有，不在 MockBukkit 的插件卸载列表中。
            HandlerList.unregisterAll(framework);
            commands.close();
            // SimpleContainer is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            context.close();
        } finally {
            // FrameworkScheduling is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            FrameworkScheduling.uninstall(scheduler);
            // TextEngine is framework-internal (@ApiStatus.Internal), not external plugin API. Do not copy into real plugins.
            texts.close();
            frameworkSingleton.close();
            MockBukkit.unmock();
        }
    }
}
