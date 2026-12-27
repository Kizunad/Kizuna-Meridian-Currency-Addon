package dev.kizuna.meridian.currency;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/** 先在双方副本里腾位，再归并实物，找零和货物都占用真实槽位。 */
record SettlementPlan(List<ItemStack> payer, List<ItemStack> payee, List<CurrencyCatalog.Bundle> debit,
                      List<CurrencyCatalog.Bundle> change) {
    record Wallets(List<ItemStack> payer, List<ItemStack> payee) {}
    private enum Side { PAYER, PAYEE }
    private record Pool(ItemStack sample, int available) {}
    /** first 是照次序该先拿的那几样；放不下再逐一试别的搭配。 */
    private record Demand(Side side, int count, List<Pool> pools, List<Pool> first) {}
    private record Pick(Side side, ItemStack sample, int count) {}

    static List<ItemStack> copy(List<ItemStack> slots) {
        return PurseSlots.copy(slots);
    }

    static SettlementPlan transfer(Wallets wallets, List<CurrencyCatalog.Bundle> debit,
                                   List<CurrencyCatalog.Bundle> change, ItemStack goods) {
        return transfer(wallets, debit, change, goods, false /* meld */);
    }

    static SettlementPlan transfer(Wallets wallets, List<CurrencyCatalog.Bundle> debit,
                                   List<CurrencyCatalog.Bundle> change, ItemStack goods, boolean meld) {
        var payee = copy(wallets.payee());
        var delivery = new ArrayList<ItemStack>();
        if (!goods.isEmpty()) {
            delivery.addAll(take(payee, stack -> ItemStack.isSameItemSameComponents(stack, goods), goods.getCount()));
        }
        var demands = new ArrayList<Demand>();
        addDemands(demands, wallets.payer(), debit, Side.PAYER);
        addDemands(demands, payee, change, Side.PAYEE);
        var packing = new Packing(new Wallets(wallets.payer(), payee), demands, delivery, meld);
        var result = packing.nextDemand(0);
        if (result == null) {
            throw new TradeRejected(TradeRejected.Reason.SPACE);
        }
        return new SettlementPlan(result.payer(), result.payee(), List.copyOf(debit), List.copyOf(change));
    }

    private static void addDemands(List<Demand> demands, List<ItemStack> slots,
                                   List<CurrencyCatalog.Bundle> bundles, Side side) {
        for (var bundle : bundles) {
            var item = BuiltInRegistries.ITEM.getOptional(bundle.item()).orElseThrow();
            var pools = new ArrayList<Pool>();
            for (var stack : slots) {
                if (stack.is(item)) {
                    addToPool(pools, stack);
                }
            }
            if (pools.stream().mapToInt(Pool::available).sum() < bundle.count()) {
                throw new TradeRejected(TradeRejected.Reason.GOODS);
            }
            var first = new ArrayList<Pool>();
            if (pools.size() > 1 && PurseSlots.purseStart(slots) < slots.size()) {
                // 刻过字和没刻字的分在身上、袋里两处时，仍要先拿身上的。
                take(copy(slots), stack -> stack.is(item), bundle.count()).forEach(stack -> addToPool(first, stack));
            }
            demands.add(new Demand(side, bundle.count(), pools, first));
        }
    }

    private static void addToPool(List<Pool> pools, ItemStack stack) {
        // 刻字等组件影响合栈能力；报价要能改选收款方已有的同组件铜钱。
        for (int i = 0; i < pools.size(); i++) {
            var pool = pools.get(i);
            if (ItemStack.isSameItemSameComponents(pool.sample(), stack)) {
                pools.set(i, new Pool(pool.sample(), Math.addExact(pool.available(), stack.getCount())));
                return;
            }
        }
        pools.add(new Pool(stack, stack.getCount()));
    }

    private record Packing(Wallets base, List<Demand> demands, List<ItemStack> goods, boolean meld,
                           List<Pick> picks) {
        Packing(Wallets base, List<Demand> demands, List<ItemStack> goods, boolean meld) {
            this(base, demands, goods, meld, new ArrayList<>());
        }

        Wallets nextDemand(int index) {
            if (index == demands.size()) {
                return fit();
            }
            var demand = demands.get(index);
            if (!demand.first().isEmpty()) {
                int before = picks.size();
                demand.first().forEach(pool -> picks.add(new Pick(demand.side(), pool.sample(), pool.available())));
                var result = nextDemand(index + 1);
                picks.subList(before, picks.size()).clear();
                if (result != null) {
                    return result;
                }
            }
            return select(index, 0, demand.count());
        }

        private Wallets select(int index, int variant, int remaining) {
            if (remaining == 0) {
                return nextDemand(index + 1);
            }
            var demand = demands.get(index);
            var pools = demand.pools();
            if (variant == pools.size()) {
                return null;
            }
            var pool = pools.get(variant);
            int rest = pools.subList(variant + 1, pools.size()).stream().mapToInt(Pool::available).sum();
            int minimum = Math.max(0, remaining - rest);
            for (int count = Math.min(remaining, pool.available()); count >= minimum; count--) {
                picks.add(new Pick(demand.side(), pool.sample(), count));
                var result = select(index, variant + 1, remaining - count);
                picks.removeLast();
                if (result != null) {
                    return result;
                }
            }
            return null;
        }

        private Wallets fit() {
            var payer = copy(base.payer());
            var payee = copy(base.payee());
            var payment = new ArrayList<ItemStack>();
            var refund = new ArrayList<ItemStack>();
            for (var pick : picks) {
                if (pick.count() == 0) {
                    continue;
                }
                Predicate<ItemStack> matches = stack -> ItemStack.isSameItemSameComponents(stack, pick.sample());
                if (pick.side() == Side.PAYER) {
                    payment.addAll(take(payer, matches, pick.count()));
                } else {
                    refund.addAll(take(payee, matches, pick.count()));
                }
            }
            if (!meld) {
                return stow(payer, payee, refund, payment);
            }
            // 先只并收进来的钱，匣里留着散铜钱好找零；还放不下才连匣里的旧钱一起并。
            var stowed = stow(payer, payee, refund, Meld.up(payment));
            if (stowed != null) {
                return stowed;
            }
            var pooled = new ArrayList<>(payment);
            for (int slot = 0; slot < payee.size(); slot++) {
                if (Meld.plainCoin(payee.get(slot))) {
                    pooled.add(payee.set(slot, ItemStack.EMPTY));
                }
            }
            return stow(payer, payee, refund, Meld.up(pooled));
        }

        private Wallets stow(List<ItemStack> payer, List<ItemStack> payee, List<ItemStack> refund,
                             List<ItemStack> payment) {
            var customer = copy(payer);
            var keeper = copy(payee);
            try {
                insert(customer, copy(refund));
                insert(customer, copy(goods));
                insert(keeper, copy(payment));
                return new Wallets(customer, keeper);
            } catch (TradeRejected noSpace) {
                return null;
            }
        }
    }

    /** 按目录登记的等值拆兑把小钱并成大面额；刻字、改名的钱原样留着。 */
    private static final class Meld {
        static boolean plainCoin(ItemStack stack) {
            return stack.getComponentsPatch().isEmpty() && CurrencyMod.catalog().isMoney(stack);
        }

        static List<ItemStack> up(List<ItemStack> coins) {
            var rest = new ArrayList<ItemStack>();
            var plain = new LinkedHashMap<Identifier, Integer>();
            for (var stack : coins) {
                if (plainCoin(stack)) {
                    plain.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()), stack.getCount(), Math::addExact);
                } else {
                    rest.add(stack);
                }
            }
            boolean changed = true;
            while (changed) {
                changed = false;
                for (var rule : CurrencyMod.catalog().upward()) {
                    int lots = plain.getOrDefault(rule.input().item(), 0) / rule.input().count();
                    if (lots > 0) {
                        plain.merge(rule.input().item(), -lots * rule.input().count(), Math::addExact);
                        plain.merge(rule.output().item(), Math.multiplyExact(lots, rule.output().count()),
                                Math::addExact);
                        changed = true;
                    }
                }
            }
            plain.forEach((id, count) -> {
                var item = BuiltInRegistries.ITEM.getOptional(id).orElseThrow();
                int limit = new ItemStack(item).getMaxStackSize();
                for (int left = count; left > 0; left -= limit) {
                    rest.add(new ItemStack(item, Math.min(left, limit)));
                }
            });
            return rest;
        }
    }

    /** 没刻字、没改名的钱，才能并、能拆。 */
    static boolean plainCoin(ItemStack stack) {
        return Meld.plainCoin(stack);
    }

    /** 把小钱并成大面额，总文数不变。 */
    static List<ItemStack> meld(List<ItemStack> coins) {
        return Meld.up(coins);
    }

    static int count(List<ItemStack> slots, Identifier id) {
        var item = BuiltInRegistries.ITEM.getOptional(id).orElseThrow();
        return slots.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).reduce(0, Math::addExact);
    }

    static List<ItemStack> takeExact(List<ItemStack> slots, ItemStack sample) {
        return take(slots, stack -> ItemStack.isSameItemSameComponents(stack, sample), sample.getCount());
    }

    static List<ItemStack> take(List<ItemStack> slots, Predicate<ItemStack> matches, int count) {
        // 先拿随身格里的，拿完再动钱袋；同一处优先取小栈。同物品带不同组件时仍按各自实物交割。
        int purse = PurseSlots.purseStart(slots);
        var indices = IntStream.range(0, slots.size()).boxed()
                .filter(index -> matches.test(slots.get(index)))
                .sorted(Comparator.comparing((Integer index) -> index >= purse)
                        .thenComparingInt(index -> slots.get(index).getCount()))
                .toList();
        var taken = new ArrayList<ItemStack>();
        int remaining = count;
        for (int index : indices) {
            var stack = slots.get(index);
            var part = stack.split(Math.min(remaining, stack.getCount()));
            remaining -= part.getCount();
            taken.add(part);
            if (remaining == 0) {
                return taken;
            }
        }
        throw new TradeRejected(TradeRejected.Reason.GOODS);
    }

    static void insert(List<ItemStack> slots, List<ItemStack> incoming) {
        // 钱先进腰上的钱袋（先并堆再占空格），放不下的再进随身格；货物不进钱袋。
        int purse = PurseSlots.purseStart(slots);
        for (var stack : incoming) {
            if (CurrencyMod.catalog().isMoney(stack)) {
                stack = stow(slots.subList(purse, slots.size()), stack);
            }
            if (!stow(slots.subList(0, purse), stack).isEmpty()) {
                throw new TradeRejected(TradeRejected.Reason.SPACE);
            }
        }
    }

    /** 先并进同种没满的栈，再占空格；一栈不超过堆叠上限。返回没放下的。 */
    private static ItemStack stow(List<ItemStack> slots, ItemStack stack) {
        for (var existing : slots) {
            if (ItemStack.isSameItemSameComponents(existing, stack)) {
                int moved = Math.min(stack.getCount(), existing.getMaxStackSize() - existing.getCount());
                existing.grow(moved);
                stack.shrink(moved);
            }
            if (stack.isEmpty()) {
                return ItemStack.EMPTY;
            }
        }
        for (int slot = 0; slot < slots.size(); slot++) {
            if (slots.get(slot).isEmpty()) {
                slots.set(slot, stack);
                return ItemStack.EMPTY;
            }
        }
        return stack;
    }
}
