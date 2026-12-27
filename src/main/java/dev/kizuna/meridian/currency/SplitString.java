package dev.kizuna.meridian.currency;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 拿钱串买便宜东西：当场解开一贯，数出该收的，剩下的归还付款方。
 * 归还时先拿收款方手里的碎银等价换掉整百文，有几块换几块，省得付款方抱走一大把散铜钱；收款方总文数不变。
 */
final class SplitString {
    private final CurrencyCatalog.Currency currency;
    private final CurrencyCatalog.Exchange rule;
    private final SettlementPlan paid;
    /** 收款方把换进来的铜钱并成大面额再入袋。 */
    private final boolean melds;
    private final int counterSlots;

    private SplitString(CurrencyCatalog.Currency currency, CurrencyCatalog.Exchange rule, SettlementPlan paid,
                        boolean melds, int counterSlots) {
        this.currency = currency;
        this.rule = rule;
        this.paid = paid;
        this.melds = melds;
        this.counterSlots = counterSlots;
    }

    /**
     * 解开付款方的一件（刻字、改名的不解），再用 {@code exact} 刚好付清。解一件必定够凑：
     * 整件和碎银付到不足一件，余数都能从散钱里数。没有能解的返回空；剩下的钱放不下报 SPACE。
     */
    static Optional<SettlementPlan> pay(SettlementPlan.Wallets wallets, CurrencyCatalog.Currency currency,
                                        boolean melds, Function<SettlementPlan.Wallets, SettlementPlan> exact) {
        var catalog = CurrencyMod.catalog();
        for (var rule : catalog.splits()) {
            var item = item(rule.input().item());
            boolean held = wallets.payer().stream().anyMatch(stack -> plain(stack, item));
            if (!held || !catalog.denomination(rule.input().item()).currency().group().equals(currency.group())) {
                continue;
            }
            var payer = SettlementPlan.copy(wallets.payer());
            SettlementPlan.take(payer, stack -> plain(stack, item), 1);
            var loose = loose(rule.output());
            var paid = exact.apply(new SettlementPlan.Wallets(PurseSlots.withCounter(payer, loose), wallets.payee()));
            return Optional.of(new SplitString(currency, rule, paid, melds, loose.size()).handBack());
        }
        return Optional.empty();
    }

    /** 能换的都换；收款方收不下那么多散钱，或付款方反而放不下，就从小的起少换一块再试。 */
    private SettlementPlan handBack() {
        var coins = swappable();
        for (int swapped = coins.size(); swapped > 0; swapped--) {
            try {
                return handBack(coins.subList(0, swapped));
            } catch (TradeRejected rejected) {
                if (rejected.reason() != TradeRejected.Reason.SPACE) {
                    throw rejected;
                }
            }
        }
        return handBack(List.of());
    }

    /** 剩下的散钱能换成哪几块大面额，大的在前；收款方刚收进的也算，刻字、改名的不算。 */
    private List<CurrencyCatalog.Coin> swappable() {
        var catalog = CurrencyMod.catalog();
        long unit = catalog.denomination(rule.output().item()).value();
        long left = rule.output().count() - paid.debit().stream()
                .filter(bundle -> bundle.item().equals(rule.output().item()))
                .mapToLong(CurrencyCatalog.Bundle::count).sum();
        var larger = catalog.denominations().stream()
                .filter(coin -> coin.currency().group().equals(currency.group()))
                .filter(coin -> coin.value() > unit && coin.value() % unit == 0)
                .sorted(Comparator.comparingLong(CurrencyCatalog.Coin::value).reversed()).toList();
        var coins = new ArrayList<CurrencyCatalog.Coin>();
        for (var coin : larger) {
            var item = item(coin.item());
            int held = paid.payee().stream().filter(stack -> plain(stack, item)).mapToInt(ItemStack::getCount).sum();
            for (long worth = coin.value() / unit; held > 0 && left >= worth; held--) {
                coins.add(coin);
                left -= worth;
            }
        }
        return coins;
    }

    private SettlementPlan handBack(List<CurrencyCatalog.Coin> coins) {
        var payer = SettlementPlan.copy(paid.payer());
        var payee = SettlementPlan.copy(paid.payee());
        // 正数是付款方净付出的件数，负数是净拿回的。
        var net = new LinkedHashMap<Identifier, Integer>();
        paid.debit().forEach(bundle -> net.merge(bundle.item(), bundle.count(), Math::addExact));
        net.merge(rule.input().item(), rule.input().count(), Math::addExact);
        net.merge(rule.output().item(), -rule.output().count(), Math::addExact);
        var refund = new ArrayList<ItemStack>();
        if (!coins.isEmpty()) {
            var cash = item(rule.output().item());
            long unit = CurrencyMod.catalog().denomination(rule.output().item()).value();
            int counted = 0;
            for (var coin : coins) {
                var item = item(coin.item());
                refund.addAll(SettlementPlan.take(payee, stack -> plain(stack, item), 1));
                net.merge(coin.item(), -1, Math::addExact);
                counted += Math.toIntExact(coin.value() / unit);
            }
            var swapped = SettlementPlan.take(payer, stack -> plain(stack, cash), counted);
            net.merge(rule.output().item(), counted, Math::addExact);
            SettlementPlan.insert(payee, melds ? SettlementPlan.meld(swapped) : swapped);
        }
        return new SettlementPlan(PurseSlots.cleared(payer, counterSlots, refund), payee,
                bundles(net, 1), bundles(net, -1));
    }

    private static List<CurrencyCatalog.Bundle> bundles(Map<Identifier, Integer> net, int sign) {
        return net.entrySet().stream().filter(entry -> entry.getValue() * sign > 0)
                .map(entry -> new CurrencyCatalog.Bundle(entry.getKey(), entry.getValue() * sign)).toList();
    }

    private static List<ItemStack> loose(CurrencyCatalog.Bundle bundle) {
        var item = item(bundle.item());
        int limit = new ItemStack(item).getMaxStackSize();
        var stacks = new ArrayList<ItemStack>();
        for (int left = bundle.count(); left > 0; left -= limit) {
            stacks.add(new ItemStack(item, Math.min(left, limit)));
        }
        return stacks;
    }

    private static boolean plain(ItemStack stack, Item item) {
        return stack.is(item) && SettlementPlan.plainCoin(stack);
    }

    private static Item item(Identifier id) {
        return BuiltInRegistries.ITEM.getOptional(id).orElseThrow();
    }
}
