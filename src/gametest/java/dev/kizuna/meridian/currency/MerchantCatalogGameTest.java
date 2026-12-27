package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.MerchantFixture.*;
import static dev.kizuna.meridian.currency.MerchantOffers.Page.BUY;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;

public final class MerchantCatalogGameTest {
    private static final Identifier ANNEX = Identifier.parse("meridian_currency_gametest:annex");

    @GameTest
    public void rejectsOldIndexAfterCatalogReorder(GameTestHelper test) throws IOException {
        try (var f = new MerchantFixture(test)) {
            f.carry(cash(1));
            var view = f.open(new ItemStack(Items.PAPER, 2), new ItemStack(Items.BOOK), ItemStack.EMPTY);
            var quoted = f.quote(view, BUY, PAPER, 1);
            var original = definition(test);
            var rows = original.getAsJsonArray("offers");
            rows.add(rows.remove(0));
            try (var replacement = pack(test, Map.of("counter", original))) {
                f.trades.reload(replacement);
                var fresh = f.trades.view(f.player, view.session());
                test.assertTrue(fresh.stock().buy().getFirst().goods().is(Items.PAPER), "货单没有换序");
                CurrencyGameTest.reject(test, TradeRejected.Reason.STALE, () -> f.confirm(quoted));
                var inventory = f.till().contents();
                CurrencyGameTest.reject(test, TradeRejected.Reason.STALE, () -> f.quote(view, BUY, BOOK, 1));
                unchanged(test, inventory, f.till());
                f.confirm(f.quote(fresh, BUY, BOOK, 1));
                test.assertTrue(f.purse().contents().stream().anyMatch(stack -> stack.is(Items.PAPER)), "新行没有交纸");
            } finally {
                f.trades.reload(test.getLevel().getServer().getResourceManager());
            }
        }
        test.succeed();
    }

    /** 重载时一份写坏：那一份沿用旧的、还能接着买，同一批里写对的照样换上。 */
    @GameTest
    public void aBrokenCatalogKeepsItsOldRowsAndLetsTheOthersIn(GameTestHelper test) throws IOException {
        try (var f = new MerchantFixture(test)) {
            f.carry(cash(1));
            var view = f.open(new ItemStack(Items.PAPER, 2), ItemStack.EMPTY);
            try (var replacement = pack(test, Map.of("counter", broken(test), "annex", definition(test)))) {
                f.trades.reload(replacement);
                test.assertTrue(f.trades.broken().equals(Set.of(CATALOG)), "写坏的没记对：" + f.trades.broken());
                test.assertTrue(f.trades.listed(at(f, ANNEX)), "写坏一份，写对的也没换上");
                f.confirm(f.quote(f.trades.view(f.player, view.session()), BUY, PAPER, 1));
                test.assertTrue(f.purse().contents().stream().anyMatch(stack -> stack.is(Items.PAPER)), "旧货单买不成");
            } finally {
                f.trades.reload(test.getLevel().getServer().getResourceManager());
            }
            test.assertTrue(f.trades.broken().isEmpty(), "修好以后还说有写坏的：" + f.trades.broken());
        }
        test.succeed();
    }

    /** 开服时一份写坏，没有旧的可用：只少那一份，不抛出去。 */
    @GameTest
    public void aBrokenCatalogAtStartupIsLeftOutAlone(GameTestHelper test) throws IOException {
        try (var files = pack(test, Map.of("counter", broken(test), "annex", definition(test)))) {
            var loaded = MerchantOffers.load(test.getLevel().getServer(), files, Map.of());
            test.assertTrue(loaded.catalogs().keySet().equals(Set.of(ANNEX)) && loaded.broken().equals(Set.of(CATALOG)),
                    "读成的 " + loaded.catalogs().keySet() + "，写坏的 " + loaded.broken());
        }
        test.succeed();
    }

    /** 货单没读成的摊位：不开窗、不抛出去，客人看到一句今天没货。 */
    @GameTest
    public void aStallWithoutItsCatalogTellsTheCustomer(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            f.customer.connection().packets().clear();
            TradeCounter.open(f.player, at(f, Identifier.parse("meridian_currency_gametest:missing")), Component.empty());
            var said = f.customer.connection().packets().stream().filter(ClientboundSystemChatPacket.class::isInstance)
                    .map(packet -> ((ClientboundSystemChatPacket) packet).content()).toList();
            test.assertTrue(said.equals(List.of(TradeCounter.label("no_offers"))), "没说今天没货：" + said);
            test.assertTrue(f.trades.trading(f.player).isEmpty(), "没有货单也开了摊");
        }
        test.succeed();
    }

    private static Stall at(MerchantFixture f, Identifier catalog) {
        return new Stall(f.stall.id(), catalog, f.stall.actor(), (viewer, actor) -> true);
    }

    private static JsonObject broken(GameTestHelper test) throws IOException {
        var twice = definition(test);
        var rows = twice.getAsJsonArray("offers");
        rows.add(rows.get(0).deepCopy());
        return twice;
    }

    @GameTest
    public void checksItemCurrencyDirectionAndOverflow(GameTestHelper test) throws IOException {
        var raw = definition(test).toString();
        List<String> invalid = List.of(raw.replace("minecraft:book", "fixture:missing"),
                raw.replace("meridian_currency:copper", "fixture:missing"), raw.replace("\"buy\"", "\"give\""),
                raw.replace("120", "0"), raw.replace("120", Long.toString(Long.MAX_VALUE)),
                raw.replace("\"target\":3", "\"target\":1.5"), raw.replace("\"count\":2", "\"count\":2.5"));
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (var json : invalid) {
            test.assertTrue(!json.equals(raw), "坏数据没有换中字段");
            try {
                MerchantOffers.parse(ops, JsonParser.parseString(json).getAsJsonObject());
            } catch (IllegalArgumentException | ArithmeticException expected) {
                continue;
            }
            test.fail("接受了非法货单 " + json);
        }
        test.succeed();
    }

    private static JsonObject definition(GameTestHelper test) throws IOException {
        var file = FileToIdConverter.json("merchant_offers").idToFile(CATALOG);
        var resources = test.getLevel().getServer().getResourceManager();
        try (var reader = resources.getResourceOrThrow(file).openAsReader()) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static MultiPackResourceManager pack(GameTestHelper test, Map<String, JsonObject> catalogs) throws IOException {
        var world = test.getLevel().getServer().getWorldPath(LevelResource.ROOT);
        var root = Files.createTempDirectory(world, "merchant-pack-");
        var folder = Files.createDirectories(root.resolve("data/meridian_currency_gametest/merchant_offers"));
        for (var entry : catalogs.entrySet()) {
            Files.writeString(folder.resolve(entry.getKey() + ".json"), entry.getValue().toString());
        }
        var info = new PackLocationInfo("trade", Component.literal("trade"), PackSource.DEFAULT, Optional.empty());
        var pack = new PathPackResources(info, root);
        return new MultiPackResourceManager(PackType.SERVER_DATA, List.of(pack));
    }
}
