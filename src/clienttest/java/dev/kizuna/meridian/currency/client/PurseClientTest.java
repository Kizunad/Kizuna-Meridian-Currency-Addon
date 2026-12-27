package dev.kizuna.meridian.currency.client;

import static dev.kizuna.meridian.currency.client.CounterFixture.player;
import static dev.kizuna.meridian.currency.client.CounterFixture.require;

import dev.kizuna.backpack3d.api.WornPouches;
import dev.kizuna.backpack3d.client.VolumeModule;
import dev.kizuna.backpack3d.client.VolumeScreen;
import dev.kizuna.backpack3d.item.ContainerItems;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornContainer;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.inventoryui.client.ClientModule;
import dev.kizuna.meridian.currency.CurrencyService;
import dev.kizuna.meridian.currency.Price;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.GameType;

/** 钱只放在腰上的钱袋里：付账前后各打开钱袋拍一张，袋里的银锭换成找回的碎银和铜钱。 */
public final class PurseClientTest implements FabricClientGameTest {
    private static final Identifier PURSE = Identifier.parse("bs3d:qian_dai");
    private static final int PRICE = 920;
    private static final int CHANGE = 80;
    private static final int SETTLE = 20;

    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            context.waitFor(client -> module().ready());
            String purse = server.computeOnServer(PurseClientTest::wearPurse);
            context.waitFor(client -> held(purse, "silver_sycee", 1));
            context.runOnClient(client -> {
                var lines = ContainerItems.create(PURSE).getTooltipLines(Item.TooltipContext.of(client.level),
                        client.player, TooltipFlag.NORMAL).stream().map(Component::getString).toList();
                require(lines.contains(Component.translatable("tooltip.meridian_currency.coin_purse").getString()),
                        "钱袋的提示框没写能付账：" + lines);
            });
            shot(context, purse, "purse-before");
            server.runOnServer(PurseClientTest::pay);
            context.waitFor(client -> held(purse, "copper_cash", CHANGE - CounterFixture.STACK)
                    || held(purse, "copper_cash", CounterFixture.STACK));
            shot(context, purse, "purse-after");
            context.runOnClient(client -> client.gui.setScreen(null));
        }
    }

    private static void shot(ClientGameTestContext context, String purse, String name) {
        context.runOnClient(client -> {
            var screen = new VolumeScreen(module());
            client.gui.setScreen(screen);
            screen.openContainer(purse);
        });
        context.waitTicks(SETTLE);
        context.takeScreenshot(TestScreenshotOptions.of(name).disableCounterPrefix());
        context.runOnClient(client -> client.gui.setScreen(null));
        context.waitTick();
    }

    private static String wearPurse(MinecraftServer server) {
        var player = player(server);
        player.setGameMode(GameType.SURVIVAL);
        player.getInventory().clearContent();
        var bag = ContainerItems.create(PURSE);
        var worn = WornContainer.newBuilder().setStackNbt(StackCodec.encode(bag, player.registryAccess()))
                .setMount(Mount.WAIST_RIGHT_FRONT);
        var storage = (PlayerStorage) player;
        storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWorn().addWorn(worn).build());
        var cell = WornPouches.cells(player, PURSE::equals, stack -> true).getFirst();
        var slots = new ArrayList<ItemStack>();
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            slots.add(player.getInventory().getItem(slot).copy());
        }
        WornPouches.restore(player, WornPouches.image(player, slots,
                List.of(cell.with(money("silver_sycee", 1)))).data());
        return cell.container();
    }

    private static void pay(MinecraftServer server) {
        var player = player(server);
        var service = CurrencyService.get(server);
        var counter = service.openTill(UUID.randomUUID(), List.of(money("copper_cash", CounterFixture.STACK),
                money("copper_cash", CHANGE - CounterFixture.STACK), new ItemStack(Items.BRICK)));
        var quote = service.quote(service.player(player), counter,
                new Price(Identifier.parse("meridian_currency:copper"), PRICE), new ItemStack(Items.BRICK));
        service.settle(UUID.randomUUID(), quote);
        require(player.getInventory().countItem(Items.BRICK) == 1
                && player.getInventory().countItem(money("copper_cash", 1).getItem()) == 0, "找零没有进钱袋");
    }

    private static boolean held(String purse, String coin, int count) {
        var item = money(coin, 1).getItem();
        return module().state().getItemsList().stream().filter(entry -> entry.getContainer().equals(purse))
                .map(entry -> module().stack(entry.getId())).anyMatch(stack -> stack.is(item) && stack.getCount() == count);
    }

    private static ItemStack money(String path, int count) {
        var id = Identifier.fromNamespaceAndPath("meridian_currency", path);
        return new ItemStack(BuiltInRegistries.ITEM.getOptional(id).orElseThrow(), count);
    }

    private static VolumeModule module() {
        return FabricLoader.getInstance().getEntrypoints("kizuna_inventory_ui", ClientModule.class).stream()
                .filter(VolumeModule.class::isInstance).map(VolumeModule.class::cast).findFirst().orElseThrow();
    }
}
