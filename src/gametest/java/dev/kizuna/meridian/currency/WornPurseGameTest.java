package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.CurrencyGameTest.CASH;
import static dev.kizuna.meridian.currency.CurrencyGameTest.COPPER;
import static dev.kizuna.meridian.currency.CurrencyGameTest.FRAGMENT;
import static dev.kizuna.meridian.currency.CurrencyGameTest.count;
import static dev.kizuna.meridian.currency.CurrencyGameTest.reject;
import static dev.kizuna.meridian.currency.CurrencyGameTest.service;
import static dev.kizuna.meridian.currency.CurrencyGameTest.stack;
import static dev.kizuna.meridian.currency.CurrencyGameTest.till;

import com.google.protobuf.ByteString;
import dev.kizuna.backpack3d.api.WornPouches;
import dev.kizuna.backpack3d.item.ContainerItems;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.Volumes;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornContainer;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.meridian.inventory.MobInventories;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 挂在腰上的钱袋、荷包：里面的钱能付账，找零先进去，流水照样补得齐。 */
public final class WornPurseGameTest {
    static final Identifier PURSE = Identifier.parse("bs3d:qian_dai");
    private static final Identifier SACHET = Identifier.parse("bs3d:he_bao");
    private static final Identifier BASKET = Identifier.parse("bs3d:gu_jia_bei_lou");
    private static final int FULL = 64;
    private static final int PRICE = 40;
    private static final int HALF = 30;
    private static final int CHANGE = 60;

    @GameTest
    public void moneyOnlyInThePursePays(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(CASH, FULL)));
            var counter = till(service(test), new ItemStack(Items.BRICK), ItemStack.EMPTY);
            buy(test, player, counter);
            test.assertTrue(inPurse(player, CASH) == FULL - PRICE && inSlots(player, CASH) == 0, "钱袋里没有按价扣钱");
            test.assertTrue(player.getInventory().contains(stack -> stack.is(Items.BRICK)), "货没有进随身格");
            test.assertTrue(count(counter, CASH) == PRICE, "对方没收到钱");
        }
        test.succeed();
    }

    @GameTest
    public void purseAndSlotsAddUp(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, SACHET, stack(CASH, HALF)));
            player.getInventory().setItem(0, stack(CASH, HALF));
            var counter = till(service(test), new ItemStack(Items.BRICK), ItemStack.EMPTY);
            buy(test, player, counter);
            test.assertTrue(count(service(test).player(player), CASH) == 2 * HALF - PRICE, "两边凑着付，余钱不对");
            test.assertTrue(count(counter, CASH) == PRICE, "对方没收到钱");
        }
        test.succeed();
    }

    /** 先花随身格里的钱，花完再动钱袋；钱袋里有正好一钱的碎银也不先动。 */
    @GameTest
    public void slotsAreSpentBeforeThePurse(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(FRAGMENT, 1), stack(CASH, FULL)));
            player.getInventory().setItem(0, stack(CASH, CHANGE));
            settle(test, player, CurrencyGameTest.FRAGMENT_WEN);
            test.assertTrue(inSlots(player, CASH) == 0 && inPurse(player, FRAGMENT) == 1
                    && inPurse(player, CASH) == FULL + CHANGE - CurrencyGameTest.FRAGMENT_WEN,
                    "没有先花身上的：随身格 " + inSlots(player, CASH) + "，袋里 " + inPurse(player, CASH));
        }
        test.succeed();
    }

    /** 身上的整钱要找零、钱袋里的零钱正好时，付钱袋里的零钱，不拆身上的整钱。 */
    @GameTest
    public void exactMoneyInThePurseBeatsBreakingALargerCoin(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(CASH, CHANGE)));
            player.getInventory().setItem(0, stack(FRAGMENT, 1));
            // 掌柜找得开，不是因为找不开才改付零钱。
            var counter = till(service(test), new ItemStack(Items.BRICK), stack(CASH, FULL), ItemStack.EMPTY);
            buy(test, player, counter);
            test.assertTrue(inSlots(player, FRAGMENT) == 1 && inPurse(player, CASH) == CHANGE - PRICE
                    && inSlots(player, CASH) == 0 && count(counter, CASH) == FULL + PRICE,
                    "拆了身上的整钱：碎银 " + inSlots(player, FRAGMENT) + "，袋里 " + inPurse(player, CASH));
        }
        test.succeed();
    }

    /** 同一处先拿张数最少的那堆；钱袋里的堆再小也排在后面。刻过字的钱不改这个次序。 */
    @GameTest
    public void theSmallestStackInTheSlotsGoesFirst(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(CASH, 1), stack(CASH, FULL)));
            player.getInventory().setItem(0, stack(CASH, FULL));
            player.getInventory().setItem(1, stack(CASH, HALF));
            settle(test, player, HALF);
            test.assertTrue(player.getInventory().getItem(1).isEmpty() && inSlots(player, CASH) == FULL
                    && inPurse(player, CASH) == FULL + 1, "没有先拿随身格里最小的那堆");

            var marked = stack(CASH, PRICE - 1);
            marked.set(DataComponents.CUSTOM_NAME, Component.literal("铺记"));
            player.getInventory().setItem(0, stack(CASH, 1));
            player.getInventory().setItem(1, marked);
            settle(test, player, PRICE);
            test.assertTrue(inSlots(player, CASH) == 0 && inPurse(player, CASH) == FULL + 1, "身上还有钱就动了钱袋");
        }
        test.succeed();
    }

    /** 报价能算、成交后的随身存档算不出来：回客人「重新看价」，钱货不动。 */
    @GameTest
    public void anImpossibleImageIsAStaleQuote(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            var held = purse(player, PURSE, stack(CASH, FULL));
            wear(player, Mount.WAIST_RIGHT_FRONT, held);
            // 同一只钱袋出现两份，随身存档不成立。
            player.getInventory().setItem(0, held.copy());
            var counter = till(service(test), new ItemStack(Items.BRICK), ItemStack.EMPTY);
            var quote = quote(test, player, counter);
            var operation = UUID.randomUUID();
            reject(test, TradeRejected.Reason.STALE, () -> service(test).settle(operation, quote));
            test.assertTrue(service(test).receipt(operation).isEmpty() && inPurse(player, CASH) == FULL
                    && count(counter, CASH) == 0, "没成交却动了钱货");
            player.getInventory().clearContent();
        }
        test.succeed();
    }

    @GameTest
    public void changeGoesToThePurseFirstAndOverflowsToSlots(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            // 钱袋一格空着，随身格里有没满的铜钱：找零仍先进钱袋的空格。
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE));
            player.getInventory().setItem(0, stack(FRAGMENT, 1));
            player.getInventory().setItem(1, stack(CASH, 1));
            pay(test, player, till(service(test), stack(CASH, CHANGE), ItemStack.EMPTY));
            test.assertTrue(inPurse(player, CASH) == CHANGE && inSlots(player, CASH) == 1, "找零没有先进钱袋");

            // 钱袋里三十文不够付，还差三十四枚满一堆；找六十文先补满钱袋，其余进随身格。
            player.getInventory().clearContent();
            clearWorn(player);
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(CASH, HALF), stack(FRAGMENT, FULL)));
            pay(test, player, till(service(test), stack(CASH, CHANGE), ItemStack.EMPTY));
            test.assertTrue(inPurse(player, CASH) == FULL && inPurse(player, FRAGMENT) == FULL - 1
                    && inSlots(player, CASH) == HALF + CHANGE - FULL, "钱袋满了，余下的找零没有进随身格");
        }
        test.succeed();
    }

    @GameTest
    public void purseInsideAnotherBagOrInASlotDoesNotCount(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            var counter = till(service(test), new ItemStack(Items.BRICK), ItemStack.EMPTY);
            wear(player, Mount.TORSO_BACK, purse(player, BASKET, purse(player, PURSE, stack(CASH, FULL))));
            reject(test, TradeRejected.Reason.FUNDS, () -> quote(test, player, counter));
            clearWorn(player);
            player.getInventory().setItem(0, purse(player, PURSE, stack(CASH, FULL)));
            reject(test, TradeRejected.Reason.FUNDS, () -> quote(test, player, counter));
        }
        test.succeed();
    }

    @GameTest
    public void goodsAndOtherThingsStayOutOfThePurse(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(CASH, PRICE)));
            for (int slot = 0; slot < player.getInventory().getNonEquipmentItems().size(); slot++) {
                player.getInventory().setItem(slot, new ItemStack(Items.STONE, FULL));
            }
            var counter = till(service(test), new ItemStack(Items.BRICK), ItemStack.EMPTY);
            reject(test, TradeRejected.Reason.SPACE, () -> quote(test, player, counter));
            // 钱袋里的砖不是钱，也不能从里面卖掉。
            player.getInventory().clearContent();
            clearWorn(player);
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, new ItemStack(Items.BRICK)));
            var buyer = till(service(test), stack(CASH, PRICE), ItemStack.EMPTY);
            reject(test, TradeRejected.Reason.GOODS, () -> service(test).quote(buyer,
                    service(test).player(player), new Price(COPPER, PRICE), new ItemStack(Items.BRICK)));
        }
        test.succeed();
    }

    @GameTest
    public void swappingThePurseMakesTheQuoteStale(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(CASH, FULL)));
            var counter = till(service(test), new ItemStack(Items.BRICK), ItemStack.EMPTY);
            var quote = quote(test, player, counter);
            clearWorn(player);
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(CASH, FULL)));
            var operation = UUID.randomUUID();
            reject(test, TradeRejected.Reason.STALE, () -> service(test).settle(operation, quote));
            test.assertTrue(service(test).receipt(operation).isEmpty() && inPurse(player, CASH) == FULL,
                    "换了一只钱袋，旧报价仍然落账");
        }
        test.succeed();
    }

    @GameTest
    public void everyCoinFitsAPurseCell(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE));
            var cell = WornPouches.cells(player, PURSE::equals, stack -> true).getFirst();
            var slots = new ArrayList<ItemStack>();
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                slots.add(player.getInventory().getItem(slot).copy());
            }
            for (var coin : CurrencyMod.catalog().denominations()) {
                WornPouches.image(player, slots, List.of(cell.with(stack(coin.item(), coin.stackLimit()))));
            }
        }
        test.succeed();
    }

    /** 流水已刷盘、玩家档还是旧的：重登照流水补齐。旧档里钱在随身格，成交前已挪进钱袋。 */
    @GameTest
    public void loginReplaysMoneyMovedIntoThePurseAfterTheLastSave(GameTestHelper test) {
        var id = UUID.randomUUID();
        var service = service(test);
        var counter = till(service, new ItemStack(Items.BRICK), ItemStack.EMPTY);
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), id, "PurseOld")) {
            var player = customer.player();
            empty(player);
            var worn = purse(player, PURSE);
            var held = purse(player, PURSE, stack(CASH, FULL));
            // 成交时的样子：装着钱的那只在腰上。
            wear(player, Mount.WAIST_RIGHT_FRONT, held);
            var entry = service.commit(UUID.randomUUID(), quote(test, player, counter));
            System.out.println("CURRENCY_CARRIED 一只钱袋的随身存档写进流水 " + entry.payerCarried().length() + " 字符");
            // 磁盘上的旧档：装着钱的那只还在随身格，腰上是另一只空的，格子里另有一堆铜钱没挪进去。
            clearWorn(player);
            wear(player, Mount.WAIST_RIGHT_FRONT, worn);
            player.getInventory().setItem(0, held.copy());
            player.getInventory().setItem(1, stack(CASH, FULL));
            test.getLevel().getServer().getPlayerList().saveAll();
        }
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), id, "PurseOld")) {
            var player = customer.player();
            test.assertTrue(inPurse(player, CASH) == FULL - PRICE && inSlots(player, CASH) == 0,
                    "重登后钱不对：袋里 " + inPurse(player, CASH) + "，随身格 " + inSlots(player, CASH));
            test.assertTrue(player.getInventory().countItem(ContainerItems.create(PURSE).getItem()) == 0,
                    "同一只钱袋在随身格里又留了一份");
            test.assertTrue(player.getInventory().countItem(Items.BRICK) == 1, "货没补上");
            service.recover(counter);
            test.assertTrue(count(counter, CASH) == PRICE, "对方没收到钱");
        }
        // 补齐后的档再读一次也不变。
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), id, "PurseOld")) {
            test.assertTrue(inPurse(customer.player(), CASH) == FULL - PRICE, "第二次重登又补了一遍");
        }
        test.succeed();
    }

    /** 卖货收钱进钱袋；商人一侧仍按自己的背囊收付。 */
    @GameTest
    public void merchantSideKeepsItsOwnPack(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            empty(f.player);
            wear(f.player, Mount.WAIST_RIGHT_FRONT, purse(f.player, PURSE));
            f.carry(new ItemStack(Items.BRICK));
            f.open(stack(CASH, FULL), ItemStack.EMPTY);
            int size = f.till().contents().size();
            f.currency.settle(UUID.randomUUID(), f.currency.quote(f.till(), f.purse(), new Price(COPPER, PRICE),
                    new ItemStack(Items.BRICK)));
            var pack = MobInventories.inventory(f.stall.actor()).snapshot();
            test.assertTrue(inPurse(f.player, CASH) == PRICE && inSlots(f.player, CASH) == 0, "卖货的钱没进钱袋");
            test.assertTrue(f.till().contents().size() == size && SettlementPlan.count(pack, CASH) == FULL - PRICE
                    && pack.stream().anyMatch(stack -> stack.is(Items.BRICK)), "商人背囊收付不对");
        }
        test.succeed();
    }

    static CurrencyRecoveryGameTest.Customer customer(GameTestHelper test) {
        var id = UUID.randomUUID();
        var customer = CurrencyRecoveryGameTest.login(test.getLevel(), id, "P" + id.toString().substring(0, 8));
        empty(customer.player());
        return customer;
    }

    private static CurrencyService.Quote quote(GameTestHelper test, ServerPlayer player, CurrencyAccount counter) {
        return service(test).quote(service(test).player(player), counter, new Price(COPPER, PRICE),
                new ItemStack(Items.BRICK));
    }

    private static void settle(GameTestHelper test, ServerPlayer player, int wen) {
        var counter = till(service(test), ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY);
        service(test).settle(UUID.randomUUID(), service(test).quote(service(test).player(player), counter,
                new Price(COPPER, wen)));
    }

    private static void buy(GameTestHelper test, ServerPlayer player, CurrencyAccount counter) {
        service(test).settle(UUID.randomUUID(), quote(test, player, counter));
    }

    private static void pay(GameTestHelper test, ServerPlayer player, CurrencyAccount counter) {
        // 只有碎银付得起：付一钱、找六十文。
        service(test).settle(UUID.randomUUID(), service(test).quote(service(test).player(player), counter,
                new Price(COPPER, CurrencyGameTest.FRAGMENT_WEN - CHANGE)));
    }

    private static void empty(ServerPlayer player) {
        player.getInventory().clearContent();
        clearWorn(player);
    }

    private static void clearWorn(ServerPlayer player) {
        var storage = (PlayerStorage) player;
        storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWorn().build());
    }

    static void wear(ServerPlayer player, Mount mount, ItemStack bag) {
        var storage = (PlayerStorage) player;
        var worn = WornContainer.newBuilder().setStackNbt(StackCodec.encode(bag, player.registryAccess()))
                .setMount(mount);
        storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().addWorn(worn).build());
    }

    /** 一只袋子，里面沿深度一格一件。 */
    static ItemStack purse(ServerPlayer player, Identifier type, ItemStack... contents) {
        var bag = ContainerItems.create(type);
        var items = new ArrayList<Item>();
        for (int z = 0; z < contents.length; z++) {
            var inner = ContainerItems.definition(contents[z]);
            var size = inner == null ? Volumes.UNIT : inner.outside();
            String id = inner == null ? UUID.randomUUID().toString() : ContainerItems.identity(contents[z]);
            ByteString nbt = StackCodec.encode(contents[z], player.registryAccess());
            items.add(Item.newBuilder().setId(id).setContainer(ContainerItems.identity(bag))
                    .setCell(Volumes.cell(0, 0, z)).setSize(size).setBaseSize(size).setStackNbt(nbt).build());
        }
        ContainerItems.setContents(bag, items);
        return bag;
    }

    static int inPurse(ServerPlayer player, Identifier coin) {
        return SettlementPlan.count(WornPouches.cells(player, type -> true, stack -> true).stream()
                .map(WornPouches.PouchCell::stack).toList(), coin);
    }

    static int inSlots(ServerPlayer player, Identifier coin) {
        return SettlementPlan.count(player.getInventory().getNonEquipmentItems(), coin);
    }
}
