package dev.kizuna.meridian.currency.client;

import dev.kizuna.meridian.currency.CurrencyMod;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.network.chat.Component;

/** 钱袋、荷包的提示框说明里面的钱能付账；背包仓不认识货币，这句由这里加。 */
public final class PurseTooltip implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> {
            if (stack.is(CurrencyMod.COIN_PURSES)) {
                lines.add(Component.translatable("tooltip.meridian_currency.coin_purse"));
            }
        });
    }
}
