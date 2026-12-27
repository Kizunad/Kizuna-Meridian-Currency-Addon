package dev.kizuna.meridian.currency;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.world.item.ItemStack;

/** 玩家一侧的格子：随身格在前，腰上钱袋的格在后。钱袋格只收钱；没有钱袋的一侧用普通列表就行。 */
final class PurseSlots extends ArrayList<ItemStack> {
    private final int purseStart;

    PurseSlots(List<ItemStack> carried, List<ItemStack> purse) {
        super(carried);
        purseStart = carried.size();
        addAll(purse);
    }

    /** 从第几格起是钱袋；没有钱袋就等于总格数。 */
    static int purseStart(List<ItemStack> slots) {
        return slots instanceof PurseSlots mixed ? mixed.purseStart : slots.size();
    }

    static List<ItemStack> copy(List<ItemStack> slots) {
        var stacks = slots.stream().map(ItemStack::copy).toList();
        int purse = purseStart(slots);
        return new PurseSlots(stacks.subList(0, purse), stacks.subList(purse, stacks.size()));
    }

    /** 在随身格末尾临时添几格，放正摊在柜上数的散钱；数完用 {@link #cleared} 收回去。 */
    static List<ItemStack> withCounter(List<ItemStack> slots, List<ItemStack> loose) {
        int purse = purseStart(slots);
        var carried = new ArrayList<>(slots.subList(0, purse));
        carried.addAll(loose);
        return new PurseSlots(carried, slots.subList(purse, slots.size()));
    }

    /** 撤掉末尾 extra 个临时格，refund 和格里剩的东西照常收进钱袋和随身格；收不下报 SPACE。 */
    static List<ItemStack> cleared(List<ItemStack> slots, int extra, List<ItemStack> refund) {
        int purse = purseStart(slots);
        var left = slots.subList(purse - extra, purse).stream().filter(stack -> !stack.isEmpty())
                .map(ItemStack::copy).toList();
        var kept = copy(new PurseSlots(slots.subList(0, purse - extra), slots.subList(purse, slots.size())));
        SettlementPlan.insert(kept, refund);
        SettlementPlan.insert(kept, left);
        return kept;
    }

    /** 随身格多出 spare 个空格，钱袋不变。 */
    static List<ItemStack> roomier(List<ItemStack> slots, int spare) {
        int purse = purseStart(slots);
        var carried = new ArrayList<>(slots.subList(0, purse));
        carried.addAll(Collections.nCopies(spare, ItemStack.EMPTY));
        return new PurseSlots(carried, slots.subList(purse, slots.size()));
    }
}
