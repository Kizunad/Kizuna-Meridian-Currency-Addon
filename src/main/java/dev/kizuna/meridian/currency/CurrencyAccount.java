package dev.kizuna.meridian.currency;

import dev.kizuna.backpack3d.api.WornPouches.PouchCell;
import dev.kizuna.backpack3d.api.WornPouches;
import dev.kizuna.meridian.inventory.MobInventories;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** 只能经创建它的服务报价与交割。公开快照不持有实物栈引用。 */
public abstract sealed class CurrencyAccount permits CurrencyAccount.PlayerAccount, CurrencyAccount.Till,
        CurrencyAccount.MobAccount {
    final CurrencyService owner;
    private final String id;

    CurrencyAccount(CurrencyService owner, String id) {
        this.owner = owner;
        this.id = id;
    }

    public final String id() {
        return id;
    }

    public abstract List<ItemStack> contents();
    abstract long watermark();
    abstract int edits();
    /** 照流水换成成交后的样子；carried 只有玩家一侧才有，旧流水里也没有。 */
    abstract void install(long sequence, CurrencyJournal.Image image);

    /** 成交后的整幅库存，和流水一起刷盘；after 与 {@link #contents} 同序同长。只算不写。 */
    CurrencyJournal.Image image(List<ItemStack> after) {
        return new CurrencyJournal.Image(slots(after), null /* carried */);
    }

    /** 格子的来历。报价后换了一只钱袋，哪怕里面的钱一样多，也算库存变了。 */
    List<?> layout() {
        return List.of();
    }

    final List<CurrencyJournal.Slot> slots(List<ItemStack> after) {
        // 原版背包上次落盘可能早于报价前的移格。包括空位的成交后整幅槽位才能覆盖旧位置。
        var slots = new ArrayList<CurrencyJournal.Slot>(after.size());
        for (int slot = 0; slot < after.size(); slot++) {
            slots.add(new CurrencyJournal.Slot(slot, owner.snapshot(after.get(slot))));
        }
        return slots;
    }

    static final class PlayerAccount extends CurrencyAccount {
        private final ServerPlayer player;
        private final List<Integer> accessibleSlots;

        PlayerAccount(CurrencyService owner, ServerPlayer player) {
            super(owner, "player/" + player.getUUID());
            this.player = player;
            // 随身格遵循正式菜单权限，口袋附属屏蔽的旧格既不能付款也不能收找零。
            var inventory = player.getInventory();
            accessibleSlots = player.inventoryMenu.slots.stream()
                    .filter(slot -> slot.container == inventory && slot.getContainerSlot() < Inventory.INVENTORY_SIZE)
                    .filter(slot -> slot.mayPickup(player))
                    .map(Slot::getContainerSlot)
                    .sorted()
                    .toList();
        }

        @Override
        public List<ItemStack> contents() {
            // 随身格在前，腰上钱袋的格在后；钱袋格只收钱，见 PurseSlots。
            var inventory = player.getInventory();
            var carried = accessibleSlots.stream().map(inventory::getItem).map(ItemStack::copy).toList();
            return new PurseSlots(carried, purses().stream().map(PouchCell::stack).toList());
        }

        private List<PouchCell> purses() {
            return WornPouches.cells(player, PlayerAccount::isPurse, CurrencyMod.catalog()::isMoney);
        }

        private static boolean isPurse(Identifier type) {
            return BuiltInRegistries.ITEM.get(type).map(item -> item.is(CurrencyMod.COIN_PURSES)).orElse(false);
        }

        @Override
        List<?> layout() {
            return purses().stream().map(PlayerAccount::place).toList();
        }

        private static List<Object> place(PouchCell cell) {
            return List.of(cell.container(), cell.x(), cell.y(), cell.z());
        }

        @Override
        CurrencyJournal.Image image(List<ItemStack> after) {
            // 记原版全部格和整份随身存档。玩家文件可能比流水旧：上次落盘后把钱从格子挪进钱袋、
            // 把钱袋从腰上摘进格子，只补其中一部分就会丢钱，或让同一只钱袋出现两份。
            var inventory = player.getInventory();
            var whole = new ArrayList<ItemStack>();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                whole.add(inventory.getItem(slot).copy());
            }
            for (int index = 0; index < accessibleSlots.size(); index++) {
                whole.set(accessibleSlots.get(index), after.get(index));
            }
            var cells = new ArrayList<PouchCell>();
            for (var cell : purses()) {
                cells.add(cell.with(after.get(accessibleSlots.size() + cells.size())));
            }
            var image = WornPouches.image(player, whole, cells);
            return new CurrencyJournal.Image(slots(image.inventory()), CurrencyJournal.pack(image.data()));
        }

        @Override
        long watermark() {
            return player.getAttachedOrElse(CurrencyMod.LAST_PAYMENT, 0L);
        }

        @Override
        int edits() {
            var online = player.level().getServer().getPlayerList().getPlayer(player.getUUID());
            if (player.isRemoved() || online != player) {
                throw new TradeRejected(TradeRejected.Reason.STALE);
            }
            return player.getInventory().getTimesChanged();
        }

        @Override
        void install(long sequence, CurrencyJournal.Image image) {
            // 附件和背包写入同一份玩家存档；原版重新读到旧档时可按流水号重放。
            Inventory inventory = player.getInventory();
            for (var slot : image.slots()) {
                int index = slot.index();
                var target = owner.decode(slot.stack());
                if (!ItemStack.matches(inventory.getItem(index), target)) {
                    inventory.setItem(index, target);
                }
            }
            if (image.carried() != null) {
                WornPouches.restore(player, CurrencyJournal.unpack(image.carried()));
            }
            player.setAttached(CurrencyMod.LAST_PAYMENT, sequence);
            inventory.setChanged();
            player.inventoryMenu.broadcastChanges();
        }
    }

    static final class MobAccount extends CurrencyAccount {
        private final Mob mob;

        MobAccount(CurrencyService owner, Mob mob) {
            super(owner, "mob/" + mob.getUUID());
            this.mob = mob;
        }

        @Override
        public List<ItemStack> contents() {
            return MobInventories.inventory(mob).snapshot();
        }

        @Override
        long watermark() {
            return mob.getAttachedOrElse(CurrencyMod.LAST_PAYMENT, 0L);
        }

        @Override
        int edits() {
            if (!mob.isAlive() || mob.isRemoved() || !MobInventories.state(mob).available()) {
                throw new TradeRejected(TradeRejected.Reason.STALE);
            }
            // 外部拾取、缴械和搬动由报价的逐格实物比较检测。
            return 0;
        }

        @Override
        void install(long revision, CurrencyJournal.Image image) {
            var pack = MobInventories.inventory(mob);
            for (var change : image.slots()) {
                var target = owner.decode(change.stack());
                int slot = change.index();
                if (!ItemStack.matches(pack.peek(slot), target)) {
                    pack.exchange(slot, target);
                }
            }
            mob.setAttached(CurrencyMod.LAST_PAYMENT, revision);
        }
    }

    static final class Till extends CurrencyAccount {
        private final List<ItemStack> slots;
        private long sequence;

        Till(CurrencyService owner, String id, List<ItemStack> opening) {
            super(owner, id);
            slots = new ArrayList<>(opening);
        }

        @Override
        public List<ItemStack> contents() {
            return SettlementPlan.copy(slots);
        }

        @Override
        long watermark() {
            return sequence;
        }

        @Override
        int edits() {
            // 钱匣只经结算服务写入，每次写入都改变流水号。
            return 0;
        }

        @Override
        void install(long revision, CurrencyJournal.Image image) {
            for (var change : image.slots()) {
                slots.set(change.index(), owner.decode(change.stack()));
            }
            sequence = revision;
        }
    }
}
