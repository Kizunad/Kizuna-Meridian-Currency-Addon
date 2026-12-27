package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.CurrencyGameTest.CASH;
import static dev.kizuna.meridian.currency.CurrencyGameTest.COPPER;
import static dev.kizuna.meridian.currency.CurrencyGameTest.count;
import static dev.kizuna.meridian.currency.CurrencyGameTest.stack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** 旧流水只留回执：库存照样补得齐，回执照样查得到，少了文件照样认得出。 */
public final class JournalTidyGameTest {
    private static final int TRADES = 4;
    private static final int PURSE = 20;

    @GameTest
    public void onlyTheNewestStockIsKept(GameTestHelper test) throws IOException {
        var directory = directory(test);
        var buyer = UUID.randomUUID();
        var seller = UUID.randomUUID();
        var service = new CurrencyService(test.getLevel().getServer(), directory);
        service.openTill(buyer, List.of(stack(CASH, PURSE), ItemStack.EMPTY));
        service.openTill(seller, List.of(ItemStack.EMPTY, ItemStack.EMPTY));
        var receipts = new java.util.ArrayList<CurrencyService.Receipt>();
        for (int trade = 0; trade < TRADES; trade++) {
            receipts.add(pay(service, buyer, seller));
        }
        test.assertTrue(files(directory) == TRADES, "每笔应当先各自刷盘");
        // 还没收拾就断电，和旧版留下的目录一个样。
        service = verify(test, directory, buyer, seller, receipts);
        var first = directory.resolve(receipts.getFirst().operationId() + ".json");
        String untouched = Files.readString(first);
        service.tidy();
        test.assertTrue(files(directory) == 1 && files(directory.resolve("receipts")) == TRADES - 1,
                "收拾后外面剩 " + files(directory) + " 笔");
        test.assertTrue(!Files.readString(directory.resolve("receipts").resolve(first.getFileName()))
                .contains("payee\":["), "旧回执还带着库存");
        verify(test, directory, buyer, seller, receipts);

        // 挪到一半断电：两处各有一份，再收拾一次就好。
        Files.writeString(first, untouched);
        service = verify(test, directory, buyer, seller, receipts);
        service.tidy();
        test.assertTrue(files(directory) == 1, "挪了一半的流水没有收拾掉");
        receipts.add(pay(service, buyer, seller));
        test.assertTrue(receipts.getLast().revision() == TRADES + 1, "流水号没有接上");
        verify(test, directory, buyer, seller, receipts);

        Files.delete(directory.resolve("receipts").resolve(first.getFileName()));
        try {
            new CurrencyService(test.getLevel().getServer(), directory);
        } catch (IllegalStateException missing) {
            test.succeed();
            return;
        }
        test.fail("少了一笔流水却照常开服");
    }

    /** 商人撤摊以后，不管那笔流水的库存盖没盖过去，重开都还认得他撤了。 */
    @GameTest
    public void aDepartedMerchantStaysDeparted(GameTestHelper test) {
        var directory = directory(test);
        var level = test.getLevel();
        var server = level.getServer();
        var trader = EntityTypes.WANDERING_TRADER.create(level, EntitySpawnReason.COMMAND);
        trader.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 1, 1))));
        test.assertTrue(level.addFreshEntity(trader), "商人入场失败");
        var service = new CurrencyService(server, directory);
        var customer = service.openTill(UUID.randomUUID(), List.of(stack(CASH, PURSE)));
        for (int visit = 0; visit < TRADES; visit++) {
            service.parcels().depart(trader, new UUID(0, visit));
            // 撤摊后又有一笔款进他的背囊，撤摊那笔的库存就没用了。
            service.settle(UUID.randomUUID(), service.quote(customer, service.merchant(trader), new Price(COPPER, 1)));
            service.tidy();
            test.assertTrue(new CurrencyService(server, directory).isParked(trader.getUUID()), "重开后忘了他已经撤摊");
            service.parcels().arrive(trader, new UUID(1, visit));
            service.tidy();
            test.assertTrue(!new CurrencyService(server, directory).isParked(trader.getUUID()), "重开后忘了他又到摊");
        }
        trader.discard();
        test.succeed();
    }

    private static CurrencyService.Receipt pay(CurrencyService service, UUID buyer, UUID seller) {
        return service.settle(UUID.randomUUID(), service.quote(service.openTill(buyer), service.openTill(seller),
                new Price(COPPER, 1)));
    }

    private static CurrencyService verify(GameTestHelper test, Path directory, UUID buyer, UUID seller,
                                          List<CurrencyService.Receipt> receipts) {
        var service = new CurrencyService(test.getLevel().getServer(), directory);
        int paid = receipts.size();
        test.assertTrue(count(service.openTill(buyer), CASH) == PURSE - paid
                && count(service.openTill(seller), CASH) == paid, "重开后钱不对");
        for (var receipt : receipts) {
            test.assertTrue(service.receipt(receipt.operationId()).orElseThrow().equals(receipt), "重开后回执不对");
        }
        return service;
    }

    private static Path directory(GameTestHelper test) {
        return test.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("journal-" + UUID.randomUUID());
    }

    private static long files(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.filter(path -> path.toString().endsWith(".json")).count();
        }
    }
}
