package dev.kizuna.meridian.currency.client;

import dev.kizuna.inventoryui.client.ClientModule;
import dev.kizuna.inventoryui.client.InventoryUiClient;
import dev.kizuna.inventoryui.window.UiWindowDefinition;
import dev.kizuna.inventoryui.window.UiWindowManager.Rect;
import dev.kizuna.inventoryui.workspace.UiVersion;
import dev.kizuna.meridian.currency.TradeCounter;
import dev.kizuna.meridian.currency.TradeWire;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import org.lwjgl.glfw.GLFW;

import static dev.kizuna.meridian.currency.client.CounterFixture.*;

public final class TradeWindowTest implements FabricClientGameTest {
    private static final int WIDE = 1280;
    private static final int TALL = 720;
    private static final int SMALL = 854;
    private static final int SHORT = 480;
    private static final int NARROW = 245;
    private static final int SCALE = 2;
    private static final int SETTLE = 4;
    private static final int CLOSE_INSET = 6;
    private static final int NOTCH = 2;
    private static final int BALANCE_LIANG = 2;
    private static final int BALANCE_WEN = 212;
    private static final int TWO_TORCH_PRICE = 6;
    private static final int BELOW_X = 46;
    private static final int BELOW_Y = 270;
    private static final int BELOW_WIDTH = 548;
    private static final int BELOW_HEIGHT = 80;
    private static final int SQUEEZED_HEIGHT = 61;
    private static final int MIN_SCREEN = 320;
    private static final int MIN_SCREEN_TALL = 240;
    private static final int FULL_WIDTH = 548;
    private static final int FULL_HEIGHT = 252;
    private static final int SPLIT_WIDTH = 374;
    private static final int MAX_NOTICE_LINES = 3;
    private static final List<String> NOTICES =
            List.of("funds", "till_funds", "change_short", "space", "sold_space", "till_space", "goods", "stale", "done");
    private static final String NOTE = "「刃口卷了，只能算这个价。」";
    /** 比正式掌柜的都长，窄窗里要折行。 */
    private static final String LONG_NOTE = "「刃口卷了，靶子上还磕出两处豁口，要重新开锋，只能算这个价。」";
    private static final String BRIEF = "「松油足，风里也不灭。」";
    /** 正式掌柜那些话里最长的一句的字数。 */
    private static final String FULL = "他把卷子转过来冲着你：「照着图走，认得几个字就够使了。」";
    private static final String FOLDED =
            "他把卷子摊开，指头顺着墨线一路划到底：「路都画在上头，腿脚跟不跟得上，那就看你自己的了。」";
    /** 三行也写不完：末行要收在省略号上。 */
    private static final String ENDLESS = FOLDED + FULL + FOLDED;
    private Language languageBefore;
    private record Size(String name, int width, int height) {}
    private ClientGameTestContext ctx;
    private TestServerContext server;
    private TradeModule module;
    private Size size;

    @Override
    public void runTest(ClientGameTestContext context) {
        ctx = context;
        try (var world = ctx.worldBuilder().create()) {
            server = world.getServer();
            server.runOnServer(s -> player(s).setGameMode(GameType.SURVIVAL));
            server.runCommand("time set noon");
            server.runCommand("gamerule advance_time false");
            module = FabricLoader.getInstance().getEntrypoints("kizuna_inventory_ui", ClientModule.class).stream()
                    .filter(TradeModule.class::isInstance).map(TradeModule.class::cast).findFirst().orElseThrow();
            // 放在最前：窄窗那一轮改过宽度，之后交易窗按玩家摆过的位置打开，不再自动落位。
            crowded();
            for (var resolution : List.of(new Size("1280", WIDE, TALL), new Size("854", SMALL, SHORT),
                    new Size("narrow", SMALL, SHORT))) {
                size = resolution;
                resize();
                exercise();
            }
            squeezed();
            classic();
            notices();
            sellingNote();
            remarks();
        }
    }

    private void resize() {
        ctx.getInput().resizeWindow(size.width(), size.height());
        ctx.runOnClient(client -> {
            client.gui.setScreen(null);
            var runtime = InventoryUiClient.runtime();
            runtime.motion(false /* enabled */);
            runtime.uiVersion(UiVersion.MODERN);
            client.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
            client.options.guiScale().set(SCALE);
            client.resizeGui();
        });
        ctx.waitFor(client -> client.getWindow().getWidth() == size.width()
                && client.getWindow().getHeight() == size.height());
    }

    private void exercise() {
        var fixture = open(Setup.STOCK);
        awaitBill();
        ctx.runOnClient(client -> {
            var stock = state().stock;
            require(stock.wallet().stream().map(TradeWire.Coin::count).toList().equals(List.of(LOOSE, 1, PAID, 1)),
                    "buy_with_change: 四种面额");
            var expected = TradeCounter.label("mixed", BALANCE_LIANG, BALANCE_WEN);
            require(stock.balance().getString().equals(expected.getString()),
                    "buy_with_change: 随身钱合计");
            movement(new Amount("pay", FRAGMENT, PAID), new Amount("change", CASH, CHANGE));
        });
        if (size.width() == WIDE) {
            checkStockLanguage();
        }
        if (size.name().equals("narrow")) {
            shot("list");
        }
        showDetails();
        shot("buy");
        lateQuote();
        click("counter:road", "back");
        awaitBill();
        click("purchase");
        awaitNotice("done");
        server.runOnServer(fixture::checkPurchase);
        pass("buy_with_change");
        sell(fixture);
        closeByTitle();
        server.runOnServer(s -> fixture.actor.discard());
        reject(Setup.FUNDS, "funds");
        reject(Setup.CHANGE, "change_short");
        reject(Setup.SPACE, "space");
        stale();
    }

    private CounterFixture open(Setup setup) {
        var fixture = server.computeOnServer(s -> new CounterFixture(s, setup));
        ctx.waitFor(client -> module.view != null);
        ctx.runOnClient(client -> {
            var manager = InventoryUiClient.runtime().workspace().windows();
            var state = manager.snapshot().stream().filter(win -> win.key().identity().equals(state().id.toString()))
                    .findFirst().orElseThrow();
            if (size.name().equals("narrow")) {
                manager.resize(state.key(), Integer.toString(NARROW), Integer.toString(state.bounds().height()));
            }
        });
        ctx.waitTicks(SETTLE);
        return fixture;
    }

    private void showDetails() {
        if (size.name().equals("narrow")) {
            click("counter:road");
            awaitBillOrNotice();
        }
    }

    private void checkStockLanguage() {
        ctx.runOnClient(client -> {
            var rows = state().stock.buy();
            var chinese = rows.stream().map(TradeWindow::availableText).toList();
            require(chinese.equals(List.of("3 卷", "32 支", "8 个")), "stock_count_language: " + chinese);
            var original = Language.getInstance();
            try {
                var english = ClientLanguage.loadFrom(client.getResourceManager(), List.of("en_us"),
                        false /* defaultRightToLeft */);
                Language.inject(english);
                var counts = rows.stream().map(TradeWindow::availableText).toList();
                require(counts.equals(List.of("3", "32", "8")), "stock_count_language: " + counts);
            } finally {
                Language.inject(original);
            }
        });
        pass("stock_count_language");
    }

    private void lateQuote() {
        click("counter:torch", "back");
        awaitBill();
        int sequence = server.computeOnServer(s -> dev.kizuna.meridian.currency.CurrencyService.get(s)
                .merchants().lastTicket(player(s)).orElseThrow().sequence());
        var late = ctx.computeOnClient(client -> {
            var state = state();
            return new TradeWire.Reply(state.id, sequence, Component.empty(), Optional.of(state.bill), state.stock,
                    Optional.empty());
        });
        click("plus");
        awaitBill();
        server.runOnServer(s -> ServerPlayNetworking.send(player(s), late));
        ctx.waitTicks(SETTLE);
        ctx.runOnClient(client -> require(state().lots == NOTCH && state().bill != null
                && state().bill.total().getString().equals(TradeCounter.label("wen", TWO_TORCH_PRICE).getString()),
                "late_quote_keeps_latest: 旧回复覆盖了两份火把"));
        click("minus");
        awaitBill();
        ctx.runOnClient(client -> require(state().lots == 1, "late_quote_keeps_latest: 减量"));
        pass("late_quote_keeps_latest");
    }

    private void sell(CounterFixture fixture) {
        click("sell");
        awaitBill();
        if (size.name().equals("narrow")) {
            click("counter:leather");
            awaitBill();
        }
        ctx.runOnClient(client -> movement(new Amount("receive", FRAGMENT, 1),
                new Amount("give_change", CASH, SALE_CHANGE)));
        shot("sell");
        click("sale");
        awaitNotice("done");
        server.runOnServer(fixture::checkSale);
        pass("sell_with_change");
    }

    private record Amount(String label, String item, int count) {
        TradeSession.Payment payment() {
            var coin = new TradeWire.Coin(Identifier.parse(item), count);
            return new TradeSession.Payment(label, List.of(coin));
        }
    }

    private void movement(Amount debit, Amount change) {
        var movement = state().payments();
        require(movement.equals(List.of(debit.payment(), change.payment())), "trade_payment_direction: " + movement);
    }

    private void reject(Setup setup, String reason) {
        var fixture = open(setup);
        awaitNotice(reason);
        showDetails();
        awaitNotice(reason);
        shot(reason);
        ctx.runOnClient(client -> require(module.view.target("purchase").action() == null,
                "rejected_button_sends_nothing: 拒绝态购买仍有动作 " + reason));
        click("purchase");
        ctx.waitTicks(SETTLE);
        ctx.runOnClient(client -> require(state().bill == null && notice(reason),
                "rejected_button_sends_nothing: 拒绝后发出了确认"));
        closeByTitle();
        server.runOnServer(s -> fixture.actor.discard());
        pass("rejected_button_sends_nothing/" + reason);
    }

    private void stale() {
        var fixture = open(Setup.STOCK);
        awaitBill();
        showDetails();
        server.runOnServer(s -> player(s).getInventory().setItem(0, net.minecraft.world.item.ItemStack.EMPTY));
        awaitNotice("stale");
        shot("stale");
        ctx.runOnClient(client -> require(state().bill == null, "stale_requires_new_quote: 旧报价仍能确认"));
        click("requote");
        awaitBill();
        server.runOnServer(s -> require(fixture.heldScrolls(s) == 0, "stale_requires_new_quote: 重新看价时交了货"));
        var id = ctx.computeOnClient(client -> state().id);
        ctx.runOnClient(client -> client.gui.screen().onClose());
        ctx.waitFor(client -> module.view == null);
        server.waitFor(s -> CounterFixture.closed(s, id));
        server.runOnServer(s -> fixture.actor.discard());
        pass("stale_requires_new_quote");
    }

    /** 屏幕下方先摆一扇窗，再开交易窗：不崩，交易窗也不比自己声明的最小高矮。 */
    private void crowded() {
        size = new Size("crowded", WIDE, TALL);
        resize();
        ctx.runOnClient(client -> InventoryUiClient.runtime().openWorkspace());
        ctx.waitTicks(SETTLE);
        var below = ctx.computeOnClient(client -> {
            var manager = InventoryUiClient.runtime().workspace().windows();
            var definition = new UiWindowDefinition("meridian_currency_clienttest:below", "below", NARROW, BELOW_HEIGHT,
                    Set.of(UiWindowDefinition.Capability.WINDOW));
            var key = manager.key(definition.windowType(), "below");
            manager.openOrFocus(definition, key, new Rect(BELOW_X, BELOW_Y, BELOW_WIDTH, BELOW_HEIGHT));
            return key;
        });
        var fixture = open(Setup.STOCK);
        awaitBill();
        shot("buy");
        ctx.runOnClient(client -> {
            var manager = InventoryUiClient.runtime().workspace().windows();
            require(manager.contains(below), "crowded_window_keeps_minimum: 下方那扇窗不在了，场景没摆成");
            var state = manager.snapshot().stream().filter(win -> win.key().identity().equals(state().id.toString()))
                    .findFirst().orElseThrow();
            var bounds = state.bounds();
            require(state.automaticBounds(), "crowded_window_keeps_minimum: 交易窗不是自动落位");
            require(bounds.width() >= state.definition().minimumWidth()
                    && bounds.height() >= state.definition().minimumHeight(),
                    "crowded_window_keeps_minimum: 交易窗被压成 " + bounds);
        });
        closeByTitle();
        ctx.runOnClient(client -> InventoryUiClient.runtime().workspace().windows().close(below));
        server.runOnServer(s -> fixture.actor.discard());
        pass("crowded_window_keeps_minimum");
    }

    /** 直接把正文压到各种矮高度和窄宽度，每一种都画一帧；开发环境画错会抛出来。 */
    private void squeezed() {
        size = new Size("squeezed", WIDE, TALL);
        resize();
        var fixture = open(Setup.STOCK);
        awaitBill();
        for (int wide : List.of(FULL_WIDTH, SPLIT_WIDTH, NARROW, CLOSE_INSET, 1)) {
            for (int tall : List.of(1, CLOSE_INSET, SQUEEZED_HEIGHT, BELOW_HEIGHT)) {
                ctx.runOnClient(client -> module.view.inflate(io.wispforest.owo.ui.core.Size.of(wide, tall)));
                ctx.waitTicks(NOTCH);
                ctx.runOnClient(client -> require(module.view.width() == wide && module.view.height() == tall,
                        "squeezed_window_draws: 尺寸没压下去，" + module.view.width() + "x" + module.view.height()));
            }
        }
        ctx.runOnClient(client -> client.gui.screen().onClose());
        ctx.waitFor(client -> module.view == null);
        server.runOnServer(s -> fixture.actor.discard());
        pass("squeezed_window_draws");
    }

    private void classic() {
        size = new Size("classic", WIDE, TALL);
        resize();
        ctx.runOnClient(client -> InventoryUiClient.runtime().uiVersion(UiVersion.CLASSIC));
        var fixture = open(Setup.STOCK);
        awaitBill();
        shot("buy");
        server.runOnServer(s -> fixture.actor.discard());
        ctx.waitFor(client -> module.view == null);
        pass("classic_factory_and_actor_close");
    }

    /** 每条提示和商品标题在三种窗口大小、两种语言下整句画出，不超右栏，也不压住按钮和钱袋栏。 */
    private void notices() {
        var failures = new java.util.ArrayList<String>();
        for (var resolution : List.of(new Size("854", SMALL, SHORT), new Size("min320", MIN_SCREEN, MIN_SCREEN_TALL),
                new Size("1280", WIDE, TALL))) {
            size = resolution;
            resize();
            var fixture = open(Setup.FUNDS);
            awaitNotice("funds");
            ctx.runOnClient(client -> {
                var manager = InventoryUiClient.runtime().workspace().windows();
                var state = manager.snapshot().stream()
                        .filter(win -> win.key().identity().equals(state().id.toString())).findFirst().orElseThrow();
                manager.resize(state.key(), Integer.toString(FULL_WIDTH), Integer.toString(FULL_HEIGHT));
            });
            ctx.waitTicks(SETTLE);
            shot("list-notice");
            report("list");
            if (ctx.computeOnClient(client -> module.view.width() < SPLIT_WIDTH)) {
                click("counter:road");
                awaitNotice("funds");
            }
            for (var key : NOTICES) {
                ctx.runOnClient(client -> {
                    state().bill = null;
                    state().notice = TradeCounter.label(key);
                });
                ctx.waitTicks(SETTLE);
                shot("notice-" + key);
                checkNotice(key, "zh_cn", failures);
                ctx.runOnClient(client -> {
                    var original = Language.getInstance();
                    client.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
                    Language.inject(ClientLanguage.loadFrom(client.getResourceManager(), List.of("en_us"),
                            false /* defaultRightToLeft */));
                    languageBefore = original;
                });
                ctx.waitTicks(SETTLE);
                if (key.equals("funds")) {
                    shot("notice-" + key + "-en");
                }
                checkNotice(key, "en_us", failures);
                ctx.runOnClient(client -> Language.inject(languageBefore));
            }
            closeByTitle();
            server.runOnServer(s -> fixture.actor.discard());
        }
        require(failures.isEmpty(), "trade_notice_fits: " + String.join("；", failures));
        pass("trade_notice_fits");
    }

    /** 卖货报得出价时，掌柜那句短话写在钱数底下：两行的也整句画出，不压按钮和钱袋栏；最小的屏幕让不出地方就不写。 */
    private void sellingNote() {
        for (var resolution : List.of(new Size("854", SMALL, SHORT), new Size("narrow", SMALL, SHORT),
                new Size("min320", MIN_SCREEN, MIN_SCREEN_TALL))) {
            size = resolution;
            resize();
            var fixture = open(Setup.STOCK);
            awaitBill();
            click("sell");
            awaitBill();
            if (ctx.computeOnClient(client -> module.view.width() < SPLIT_WIDTH)) {
                click("counter:leather");
                awaitBill();
            }
            for (var words : List.of(NOTE, LONG_NOTE)) {
                ctx.runOnClient(client -> state().notice = Component.literal(words));
                ctx.waitTicks(SETTLE);
                shot(words.equals(NOTE) ? "sell-note" : "sell-note-long");
                ctx.runOnClient(client -> {
                    var view = module.view;
                    var button = view.target("sale").rect();
                    var shown = String.join("", view.noticeLines);
                    boolean hidden = size.name().equals("min320") && shown.isEmpty();
                    require(hidden || shown.equals(words), "selling_note_fits: " + size.name() + " 没画全 " + view.noticeLines);
                    require(hidden || view.noticeArea.y() + view.noticeArea.height() <= button.y(),
                            "selling_note_fits: " + size.name() + " 压住按钮");
                    require(shown.isEmpty() || button.y() + button.height() <= view.walletTop,
                            "selling_note_fits: " + size.name() + " 按钮压住钱袋栏");
                    require(button.height() > 0 && view.target("sale").action() != null,
                            "selling_note_fits: 有了短话就卖不成");
                });
            }
            closeByTitle();
            server.runOnServer(s -> fixture.actor.discard());
        }
        pass("selling_note_fits");
    }

    /**
     * 点一样货，招呼那一行换成掌柜说它的话：短的一句、正式掌柜里最长的那么长一句、要折两行的一句，三种窗口大小各拍。
     * 正式那么长的在 854 要整句画出，折两行的在窄而高的窗里要整句画出；矮窄窗也要画全两行。
     * 再长的写不完，末行收在省略号上。哪一种都不许把按钮挤到钱袋栏上。
     */
    private void remarks() {
        for (var scene : List.of(new Remark(new Size("854", SMALL, SHORT), FULL_WIDTH, List.of(BRIEF, FULL)),
                new Remark(new Size("narrow", SMALL, SHORT), NARROW, List.of(BRIEF, FULL, FOLDED)),
                new Remark(new Size("narrow-tall", WIDE, TALL), NARROW, List.of(BRIEF, FULL, FOLDED)))) {
            size = scene.size();
            resize();
            for (var words : List.of(BRIEF, FULL, FOLDED, ENDLESS)) {
                var fixture = server.computeOnServer(s -> new CounterFixture(s, Setup.STOCK,
                        goods -> Optional.of(Component.literal(goods.is(Items.TORCH) ? words : BRIEF))));
                ctx.waitFor(client -> module.view != null);
                ctx.runOnClient(client -> {
                    var manager = InventoryUiClient.runtime().workspace().windows();
                    var window = manager.snapshot().stream()
                            .filter(win -> win.key().identity().equals(state().id.toString())).findFirst().orElseThrow();
                    manager.resize(window.key(), Integer.toString(scene.width()), Integer.toString(FULL_HEIGHT));
                });
                awaitBill();
                ctx.waitTicks(SETTLE);
                ctx.runOnClient(client -> require(state().words.equals(state().greeting),
                        "remark_replaces_greeting: 还没点货，招呼就换了"));
                click("counter:torch");
                ctx.waitFor(client -> state().words.getString().equals(words));
                awaitBill();
                ctx.waitTicks(SETTLE);
                String name = words.equals(BRIEF) ? "brief" : words.equals(FULL) ? "full" : words.equals(FOLDED) ? "folded" : "endless";
                shot("remark-" + name);
                report("remark-" + name);
                ctx.runOnClient(client -> require(!scene.whole().contains(words)
                        || module.view.clipped.stream().noneMatch(text -> text.startsWith(words)),
                        "remark_replaces_greeting: " + size.name() + " 没画全 " + words));
                ctx.runOnClient(client -> {
                    var shown = module.view.greetingLines;
                    require(!words.equals(ENDLESS) || shown.getLast().endsWith("…"),
                            "remark_replaces_greeting: " + size.name() + " 截断了没有省略号 " + shown);
                    var button = module.view.target("purchase").rect();
                    require(button.y() + button.height() <= module.view.walletTop,
                            "remark_replaces_greeting: " + size.name() + " 按钮压住钱袋栏");
                });
                closeByTitle();
                server.runOnServer(s -> fixture.actor.discard());
            }
        }
        pass("remark_replaces_greeting");
    }

    /** 说货的话拍一种窗口：正文多宽，哪几句必须整句画出。 */
    private record Remark(Size size, int width, List<String> whole) { }

    private void report(String view) {
        ctx.runOnClient(client -> System.out.println("TRADE_WINDOW_CLIPPED " + size.name() + " " + view + " "
                + module.view.width() + "x" + module.view.height() + " " + module.view.clipped));
    }

    private void checkNotice(String key, String locale, List<String> failures) {
        report(key + " " + locale);
        ctx.runOnClient(client -> {
            var view = module.view;
            var area = view.noticeArea;
            var where = size.name() + " " + locale + " " + key;
            var button = view.target(key.equals("stale") || key.equals("done") ? "requote" : "purchase").rect();
            var full = TradeCounter.label(key).getString().replace(" ", "");
            var shown = String.join("", view.noticeLines).replace(" ", "");
            if (!shown.equals(full)) {
                failures.add(where + " 没画全：" + view.noticeLines);
            }
            var goods = view.session.rows().get(view.session.row).goods().getHoverName().getString();
            if (!String.join("", view.headingLines).replace(" ", "").equals(goods.replace(" ", ""))) {
                failures.add(where + " 商品标题没画全：" + view.headingLines);
            }
            for (var line : view.noticeLines) {
                if (client.font.width(line) > area.width()) {
                    failures.add(where + " 超宽：" + line);
                }
            }
            for (var line : view.noticeLines) {
                if (!line.isEmpty() && "，。、；：！？,.;:!?".indexOf(line.charAt(0)) >= 0) {
                    failures.add(where + " 标点落在行首：" + view.noticeLines);
                }
            }
            if (view.clipped.stream().anyMatch(text -> text.startsWith("price "))) {
                failures.add(where + " 价钱被裁：" + view.clipped);
            }
            if (view.noticeLines.size() > MAX_NOTICE_LINES
                    || area.y() + view.noticeLines.size() * client.font.lineHeight > button.y()) {
                failures.add(where + " 提示压住按钮，行数 " + view.noticeLines.size());
            }
            if (button.y() + button.height() > view.walletTop) {
                failures.add(where + " 按钮压住钱袋栏");
            }
        });
    }

    private void closeByTitle() {
        UUID id = ctx.computeOnClient(client -> state().id);
        ctx.runOnClient(client -> {
            var view = module.view;
            press(client, view.x() + view.width() - CLOSE_INSET, view.y() - CLOSE_INSET);
        });
        ctx.waitFor(client -> module.view == null);
        server.waitFor(s -> CounterFixture.closed(s, id));
    }

    private TradeSession state() {
        return module.view.session;
    }

    private void click(String key, String back) {
        if (size.name().equals("narrow")) {
            click(back);
        }
        click(key);
    }

    private void click(String key) {
        ctx.waitTick();
        ctx.runOnClient(client -> {
            var area = module.view.target(key).rect();
            press(client, area.x() + area.width() / NOTCH, area.y() + area.height() / NOTCH);
        });
        ctx.waitTick();
    }

    private static void press(Minecraft client, int x, int y) {
        var event = new MouseButtonEvent(x, y, new MouseButtonInfo(GLFW.GLFW_MOUSE_BUTTON_LEFT, 0));
        client.gui.screen().mouseClicked(event, false /* doubleClick */);
        client.gui.screen().mouseReleased(event);
    }

    private void shot(String name) {
        ctx.runOnClient(client -> client.gui.toastManager().clear());
        ctx.waitTick();
        ctx.takeScreenshot(TestScreenshotOptions.of("trade-" + size.name() + "-" + name).disableCounterPrefix());
    }

    private void awaitBill() {
        ctx.waitFor(client -> module.view != null && state().bill != null);

    }

    private void awaitBillOrNotice() {
        ctx.waitFor(client -> state().bill != null || !state().notice.getString().isEmpty());
    }

    private void awaitNotice(String key) {
        ctx.waitFor(client -> module.view != null && notice(key));
    }

    private boolean notice(String key) {
        return state().notice.getString().equals(TradeCounter.label(key).getString());
    }

    private void pass(String test) {
        System.out.println("TRADE_WINDOW_OK " + size.name() + " " + test);
    }
}
