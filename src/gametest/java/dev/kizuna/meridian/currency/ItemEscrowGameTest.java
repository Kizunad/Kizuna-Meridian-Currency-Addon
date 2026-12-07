package dev.kizuna.meridian.currency;

import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public final class ItemEscrowGameTest {
    private static final int BREAD = 5;
    private static final int INGOTS = 3;

    @GameTest
    public void depositAndClaimReturnTheExactStacksOnce(GameTestHelper test) {
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), UUID.randomUUID(), "Escrow")) {
            var player = customer.player();
            var service = CurrencyService.get(test.getLevel().getServer());
            var escrow = service.items();
            var marked = marked();
            var bread = new ItemStack(Items.BREAD, BREAD);
            var inventory = player.getInventory();
            inventory.clearContent();
            inventory.setItem(0, marked.copy());
            inventory.setItem(1, bread.copy());
            inventory.setItem(2, marked.copy());
            inventory.setItem(3, bread.copy());
            var box = UUID.randomUUID();
            var deposit = UUID.randomUUID();
            var first = escrow.deposit(deposit, service.player(player), box, List.of(marked, bread));
            test.assertTrue(first.equals(escrow.deposit(deposit, service.player(player), box, List.of(marked, bread))),
                    "重试存入换了回执");
            test.assertTrue(count(inventory, marked) == INGOTS, "重试存入多收了实物，剩 " + count(inventory, marked));
            test.assertTrue(count(inventory, bread) == BREAD, "面包存多了或没存，剩 " + count(inventory, bread));
            test.assertTrue(escrow.contents(box).size() == 2, "托管匣不是原来两栈：" + escrow.contents(box));
            var claim = UUID.randomUUID();
            var back = escrow.claim(claim, box, service.player(player));
            test.assertTrue(back.equals(escrow.claim(claim, box, service.player(player))), "重试领取换了回执");
            test.assertTrue(count(inventory, marked) == INGOTS * 2, "带名字的锭没有原样回来");
            test.assertTrue(count(inventory, bread) == BREAD * 2, "面包件数不对：" + count(inventory, bread));
            test.assertTrue(escrow.contents(box).isEmpty(), "领取后托管匣还有货");
        }
        test.succeed();
    }

    @GameTest
    public void reusedOperationForAnotherIntentConflicts(GameTestHelper test) {
        // 同一操作号拿去做另一件事（换托管匣、换货、换领取的匣）要报冲突，不能拿旧回执冒充已办。
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), UUID.randomUUID(), "Reuse")) {
            var player = customer.player();
            var service = CurrencyService.get(test.getLevel().getServer());
            var escrow = service.items();
            var marked = marked();
            var bread = new ItemStack(Items.BREAD, BREAD);
            var inventory = player.getInventory();
            inventory.clearContent();
            inventory.setItem(0, marked.copy());
            inventory.setItem(1, bread.copy());
            var box = UUID.randomUUID();
            var other = UUID.randomUUID();
            var deposit = UUID.randomUUID();
            escrow.deposit(deposit, service.player(player), box, List.of(marked));
            CurrencyGameTest.reject(test, TradeRejected.Reason.OPERATION_CONFLICT,
                    () -> escrow.deposit(deposit, service.player(player), other, List.of(marked)));
            CurrencyGameTest.reject(test, TradeRejected.Reason.OPERATION_CONFLICT,
                    () -> escrow.deposit(deposit, service.player(player), box, List.of(bread)));
            test.assertTrue(count(inventory, bread) == BREAD && escrow.contents(other).isEmpty(), "冲突的存入动了实物");
            var prize = UUID.randomUUID();
            escrow.stock(prize, List.of(new ItemStack(Items.APPLE)));
            var claim = UUID.randomUUID();
            escrow.claim(claim, box, service.player(player));
            CurrencyGameTest.reject(test, TradeRejected.Reason.OPERATION_CONFLICT,
                    () -> escrow.claim(claim, prize, service.player(player)));
            test.assertTrue(escrow.contents(prize).size() == 1, "冲突的领取清了别的托管匣");
        }
        test.succeed();
    }

    @GameTest
    public void claimWithoutSpaceKeepsTheEscrowForLater(GameTestHelper test) {
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), UUID.randomUUID(), "Full")) {
            var player = customer.player();
            var service = CurrencyService.get(test.getLevel().getServer());
            var escrow = service.items();
            var marked = marked();
            var inventory = player.getInventory();
            inventory.clearContent();
            inventory.setItem(0, marked.copy());
            var box = UUID.randomUUID();
            escrow.deposit(UUID.randomUUID(), service.player(player), box, List.of(marked));
            for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
                inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, Items.COBBLESTONE.getDefaultMaxStackSize()));
            }
            var claim = UUID.randomUUID();
            CurrencyGameTest.reject(test, TradeRejected.Reason.SPACE,
                    () -> escrow.claim(claim, box, service.player(player)));
            test.assertTrue(service.receipt(claim).isEmpty(), "放不下时写了领取回执");
            test.assertTrue(escrow.contents(box).size() == 1, "放不下时托管匣被清空");
            inventory.setItem(0, ItemStack.EMPTY);
            escrow.claim(claim, box, service.player(player));
            test.assertTrue(count(inventory, marked) == INGOTS, "腾出空位后没有领回原物");
        }
        test.succeed();
    }

    @GameTest
    public void stockIsSeededOnceAndMismatchMovesNothing(GameTestHelper test) {
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), UUID.randomUUID(), "Stock")) {
            var player = customer.player();
            var service = CurrencyService.get(test.getLevel().getServer());
            var escrow = service.items();
            var box = UUID.randomUUID();
            var goods = List.of(new ItemStack(Items.IRON_INGOT, INGOTS));
            escrow.stock(box, goods);
            escrow.stock(box, goods);
            test.assertTrue(escrow.contents(box).size() == 1, "预置货重复放了");
            var inventory = player.getInventory();
            inventory.clearContent();
            escrow.claim(UUID.randomUUID(), box, service.player(player));
            escrow.stock(box, goods);
            test.assertTrue(escrow.contents(box).isEmpty(), "领走后再次预置又造了货");
            var bread = new ItemStack(Items.BREAD, BREAD);
            inventory.setItem(1, bread.copy());
            var wanted = bread.copyWithCount(BREAD + 1);
            var other = UUID.randomUUID();
            CurrencyGameTest.reject(test, TradeRejected.Reason.GOODS,
                    () -> escrow.deposit(UUID.randomUUID(), service.player(player), other, List.of(wanted)));
            test.assertTrue(count(inventory, bread) == BREAD && escrow.contents(other).isEmpty(),
                    "件数对不上时仍移动了实物");
        }
        test.succeed();
    }

    @GameTest
    public void escrowAndReceiptsSurviveAJournalReopen(GameTestHelper test) {
        var server = test.getLevel().getServer();
        try (var customer = CurrencyRecoveryGameTest.login(test.getLevel(), UUID.randomUUID(), "Reopen")) {
            var player = customer.player();
            var marked = marked();
            var inventory = player.getInventory();
            inventory.clearContent();
            inventory.setItem(0, marked.copy());
            var box = UUID.randomUUID();
            var deposit = UUID.randomUUID();
            var stored = CurrencyService.get(server).items()
                    .deposit(deposit, CurrencyService.get(server).player(player), box, List.of(marked));
            CurrencyService.close(server);
            var reopened = CurrencyService.get(server);
            test.assertTrue(stored.equals(reopened.receipt(deposit).orElse(null)), "重开后存入回执丢了");
            test.assertTrue(reopened.items().contents(box).size() == 1, "重开后托管匣空了");
            reopened.items().claim(UUID.randomUUID(), box, reopened.player(player));
            test.assertTrue(count(inventory, marked) == INGOTS, "重开后没有领回原物");
        }
        test.succeed();
    }

    private static ItemStack marked() {
        var stack = new ItemStack(Items.IRON_INGOT, INGOTS);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("系带死结"));
        return stack;
    }

    private static int count(Inventory inventory, ItemStack sample) {
        int total = 0;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            var stack = inventory.getItem(slot);
            if (ItemStack.isSameItemSameComponents(stack, sample)) {
                total += stack.getCount();
            }
        }
        return total;
    }
}
